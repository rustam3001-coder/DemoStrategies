package velox.api.layer1.addons.zones;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Own stop / iceberg detection from the MBO stream plus the trade stream. Independent of Bookmap's
 * "Stops&Icebergs On-Chart" add-on.
 *
 * <h3>Stop run</h3>
 * Executions of one aggressor are bundled into a run. Key = {@code TradeInfo.aggressorOrderId} if the feed provides it,
 * otherwise "aggressor side" (a run then ends after a pause of {@code mboRunGapMs}). A run is reported when it has ended
 * (pause) and spans at least {@code mboRunMinLevels} price levels (span = highest - lowest traded level + 1). The
 * minimum volume is applied afterwards by the spike engine.
 *
 * <h3>Iceberg (indication, not proof)</h3>
 * Per (side, price): a passive order is executed, shortly after (within {@code mboIceReloadMs}) a new order appears at the
 * same price on the same side (onMboSend, or onMboReplace with unchanged price and larger size). That counts as one
 * reload. A refill smaller than half of the consumed order is not counted. From {@code mboIceMinReloads} reloads inside
 * a sequence (pause between steps at most {@code mboIceWindowSec}) the executed volume is reported, afterwards after every further reload.
 * The reported size is the volume executed against that level since the previous report.
 * Because the feed order "trade first or book update first" is unknown, a refill that arrives up to 20 ms BEFORE its
 * trade is paired as well - but only inside an already running sequence.
 *
 * Sizes are converted to contracts with the instrument's size multiplier. All public methods are synchronized.
 */
public final class MboEventDetector {

    public interface Sink {
        /** A stop run (one aggressor sweeping several levels) has ended. Levels are price levels (ticks). */
        void onStopRun(double lowLevel, double highLevel, double endLevel, int contracts, boolean buyAggressor,
                long startNs, long endNs);

        /**
         * Iceberg indication at one level. {@code contracts} = volume executed against the level since the previous
         * report of the same sequence (the first report carries everything since the sequence began),
         * {@code reloads} = reloads so far.
         */
        void onIceberg(double level, int contracts, int reloads, boolean passiveIsBid, long timeNs);
    }

    private static final long REVERSE_EPS_NS = 20_000_000L;
    private static final double ICE_MIN_REFILL_RATIO = 0.5;
    private static final int MAX_ORDERS = 400_000;
    private static final long PRUNE_INTERVAL_NS = 1_000_000_000L;

    private static final class Ord {
        boolean bid;
        int price;
        double size;
        double peak;     // largest size this order has had (= its displayed quantity before it was hit)
    }

    private static final class Run {
        boolean buy;
        long startNs;
        long lastNs;
        double size;
        long lo = Long.MAX_VALUE;
        long hi = Long.MIN_VALUE;
        long endLevel;
    }

    private static final class Level {
        long lastTouchNs;          // last execution or counted reload
        long lastExecNs;
        boolean execPending;       // an execution happened that has not been matched with a refill yet
        int execCount;
        int reloads;
        double consumedSize;       // displayed size of the order that was hit last (0 = unknown)
        double volTotal;           // volume executed during this sequence
        double volReported;        // part of volTotal that was already reported
        boolean epCounted;         // sequence counted in the statistics
        boolean epOkCounted;
        long unmatchedSendNs;      // newest refill candidate that had no execution before it
        double unmatchedSendSize;
        boolean unmatchedSend;

        void reset() {
            lastTouchNs = 0;
            lastExecNs = 0;
            execPending = false;
            execCount = 0;
            reloads = 0;
            consumedSize = 0;
            volTotal = 0;
            volReported = 0;
            epCounted = false;
            epOkCounted = false;
            unmatchedSend = false;
        }
    }

    private final Sink sink;
    private final Supplier<ZoneSettings> settings;
    private final DoubleSupplier sizeMultiplier;

    private final Map<String, Ord> orders = new HashMap<>();
    private final Map<String, Run> runs = new HashMap<>();
    private final Map<Long, Level> levels = new HashMap<>();
    private long lastNs;
    private long lastPruneNs;

    // ---- diagnostics (read by InstrumentState, logged every minute)
    private long cSend, cReplace, cCancel, cUnknownReplace, cUnknownCancel;
    private long cTrades, cAggId, cPassId, cPassIdKnown, cExecStart, cExecEnd;
    private long cRunsClosed, cRunsQualified, cRefillCandidates, cReloads, cReverse, cIceEmits, cStopEmits;
    private long cRunsSizeOk, cRunsSpanOk, cZeroSize, cEpisodes, cEpisodesOk;
    private double maxEpisodeVol;
    private double maxRunSize;
    private long maxRunSpan;
    private boolean ordersOverflowLogged;

    public MboEventDetector(Sink sink, Supplier<ZoneSettings> settings, DoubleSupplier sizeMultiplier) {
        this.sink = sink;
        this.settings = settings;
        this.sizeMultiplier = sizeMultiplier;
    }

    // ------------------------------------------------------------------ MBO events

    public synchronized void onMboSend(String orderId, boolean isBid, int price, int rawSize, long nowNs) {
        long now = tick(nowNs);
        closeIdleRuns(now, settings.get());
        cSend++;
        double size = contracts(rawSize);
        if (orders.size() >= MAX_ORDERS) {
            orders.clear();   // safety valve; the book is rebuilt from new events
            ordersOverflowLogged = true;
        }
        Ord o = new Ord();
        o.bid = isBid;
        o.price = price;
        o.size = size;
        o.peak = size;
        orders.put(orderId, o);
        refillCandidate(isBid, price, size, now, settings.get());
    }

    public synchronized void onMboReplace(String orderId, int price, int rawSize, long nowNs) {
        long now = tick(nowNs);
        closeIdleRuns(now, settings.get());
        cReplace++;
        Ord o = orders.get(orderId);
        if (o == null) {
            cUnknownReplace++;
            return;
        }
        double size = contracts(rawSize);
        boolean samePrice = o.price == price;
        boolean grew = size > o.size;
        o.price = price;
        o.size = size;
        o.peak = samePrice ? Math.max(o.peak, size) : size;
        if (samePrice && grew) refillCandidate(o.bid, price, size, now, settings.get());
    }

    public synchronized void onMboCancel(String orderId, long nowNs) {
        long now = tick(nowNs);
        closeIdleRuns(now, settings.get());
        cCancel++;
        if (orders.remove(orderId) == null) cUnknownCancel++;
    }

    // ------------------------------------------------------------------ trades

    public synchronized void onTrade(double price, int rawSize, boolean bidAggressor, String aggressorOrderId,
            String passiveOrderId, boolean execStart, boolean execEnd, long nowNs) {
        long now = tick(nowNs);
        ZoneSettings s = settings.get();
        double size = contracts(rawSize);
        long lvl = Math.round(price);
        cTrades++;
        boolean hasAgg = aggressorOrderId != null && !aggressorOrderId.isEmpty();
        if (hasAgg) cAggId++;
        if (passiveOrderId != null && !passiveOrderId.isEmpty()) cPassId++;
        if (execStart) cExecStart++;
        if (execEnd) cExecEnd++;

        closeIdleRuns(now, s);
        // Live data: the closing marker of an execution chain is a trade of size 0 (and has no order ids). It is not an
        // execution, so it must neither count as volume nor mark a price level as "just executed".
        if (rawSize <= 0) {
            cZeroSize++;
            return;
        }

        // ---- stop run bundling
        String key;
        if (hasAgg) {
            key = "A" + aggressorOrderId;
        } else {
            // Live data (Rithmic, 14.12.2026): about a third of the trades carry no order ids, and their number equals the
            // number of trades flagged execEnd. Such a trade is attached to the newest open run of the same side.
            key = newestOpenRunKey(bidAggressor, now, s);
            if (key == null) key = bidAggressor ? "SB" : "SA";
        }
        Run r = runs.get(key);
        if (r != null && now - r.lastNs > gapNs(s)) {
            closeRun(r, s);
            runs.remove(key);
            r = null;
        }
        if (r == null) {
            r = new Run();
            r.buy = bidAggressor;
            r.startNs = now;
            runs.put(key, r);
        }
        r.size += size;
        r.lastNs = now;
        r.lo = Math.min(r.lo, lvl);
        r.hi = Math.max(r.hi, lvl);
        r.endLevel = lvl;

        // ---- iceberg: the passive side is the opposite of the aggressor
        boolean passiveBid = !bidAggressor;
        double known = 0;
        if (passiveOrderId != null) {
            Ord o = orders.get(passiveOrderId);
            if (o != null) {
                known = o.peak;
                cPassIdKnown++;
            }
        }
        execution(lvl, passiveBid, size, known, now, s);
    }

    /** Housekeeping without new data (called from every MBO/trade event anyway). */
    public synchronized void advance(long nowNs) {
        long now = tick(nowNs);
        closeIdleRuns(now, settings.get());
    }

    // ------------------------------------------------------------------ iceberg logic

    private static long levelKey(long price, boolean bid) { return price * 2 + (bid ? 1 : 0); }

    private void execution(long lvl, boolean passiveBid, double size, double knownDisplayed, long now, ZoneSettings s) {
        Level L = levels.computeIfAbsent(levelKey(lvl, passiveBid), k -> new Level());
        resetIfStale(L, now, s);
        // refill reported BEFORE the trade (book update first): pair it, but only inside a running sequence
        if (L.unmatchedSend && L.execCount > 0 && now - L.unmatchedSendNs <= REVERSE_EPS_NS
                && refillBigEnough(L, L.unmatchedSendSize)) {
            cReverse++;
            countReload(L, lvl, passiveBid, now, s);
        }
        L.unmatchedSend = false;
        L.lastExecNs = now;
        L.lastTouchNs = now;
        L.execPending = true;
        L.execCount++;
        L.volTotal += size;
        if (knownDisplayed > 0) L.consumedSize = knownDisplayed;
    }

    private void refillCandidate(boolean bid, long price, double size, long now, ZoneSettings s) {
        Level L = levels.get(levelKey(price, bid));
        if (L == null) return;                   // nothing was executed here, so nothing to refill
        cRefillCandidates++;
        resetIfStale(L, now, s);
        if (L.execPending && now - L.lastExecNs <= reloadNs(s) && refillBigEnough(L, size)) {
            L.execPending = false;
            L.unmatchedSend = false;
            countReload(L, price, bid, now, s);
        } else {
            L.unmatchedSend = true;
            L.unmatchedSendNs = now;
            L.unmatchedSendSize = size;
        }
    }

    private static boolean refillBigEnough(Level L, double size) {
        return L.consumedSize <= 0 || size >= ICE_MIN_REFILL_RATIO * L.consumedSize;
    }

    private void countReload(Level L, long lvl, boolean passiveBid, long now, ZoneSettings s) {
        L.reloads++;
        L.lastTouchNs = now;
        cReloads++;
        if (L.reloads >= Math.max(1, s.mboIceMinReloads)) {
            int total = (int) Math.max(1, Math.round(L.volTotal));
            int contracts = (int) Math.max(1, Math.round(L.volTotal - L.volReported));
            L.volReported = L.volTotal;
            if (!L.epCounted) {
                L.epCounted = true;
                cEpisodes++;
            }
            if (!L.epOkCounted && total >= s.iceMinValue) {
                L.epOkCounted = true;
                cEpisodesOk++;
            }
            if (L.volTotal > maxEpisodeVol) maxEpisodeVol = L.volTotal;
            cIceEmits++;
            sink.onIceberg(lvl, contracts, L.reloads, passiveBid, now);
        }
    }

    private void resetIfStale(Level L, long now, ZoneSettings s) {
        if (L.lastTouchNs != 0 && now - L.lastTouchNs > windowNs(s)) L.reset();
    }

    // ------------------------------------------------------------------ stop run logic

    private void closeIdleRuns(long now, ZoneSettings s) {
        if (runs.isEmpty()) return;
        long gap = gapNs(s);
        Iterator<Map.Entry<String, Run>> it = runs.entrySet().iterator();
        while (it.hasNext()) {
            Run r = it.next().getValue();
            if (now - r.lastNs > gap) {
                it.remove();
                closeRun(r, s);
            }
        }
    }

    private String newestOpenRunKey(boolean buy, long now, ZoneSettings s) {
        String best = null;
        long bestNs = Long.MIN_VALUE;
        long gap = gapNs(s);
        for (Map.Entry<String, Run> e : runs.entrySet()) {
            Run r = e.getValue();
            if (r.buy == buy && now - r.lastNs <= gap && r.lastNs >= bestNs) {
                bestNs = r.lastNs;
                best = e.getKey();
            }
        }
        return best;
    }

    private void closeRun(Run r, ZoneSettings s) {
        cRunsClosed++;
        long span = r.hi - r.lo + 1;
        if (r.size > maxRunSize) maxRunSize = r.size;
        if (span > maxRunSpan) maxRunSpan = span;
        if (r.size >= s.stopMinValue) cRunsSizeOk++;
        if (span >= s.mboRunMinLevels) cRunsSpanOk++;
        if (span >= s.mboRunMinLevels) {
            cRunsQualified++;
            cStopEmits++;
            sink.onStopRun(r.lo, r.hi, r.endLevel, (int) Math.max(1, Math.round(r.size)), r.buy, r.startNs, r.lastNs);
        }
    }

    // ------------------------------------------------------------------ helpers

    private long tick(long nowNs) {
        long now = Math.max(nowNs, lastNs);
        lastNs = now;
        if (now - lastPruneNs >= PRUNE_INTERVAL_NS) {
            lastPruneNs = now;
            ZoneSettings s = settings.get();
            long keep = windowNs(s) * 2;
            levels.values().removeIf(L -> L.lastTouchNs != 0 ? now - L.lastTouchNs > keep : true);
        }
        return now;
    }

    private double contracts(int raw) { return raw / Math.max(1e-9, sizeMultiplier.getAsDouble()); }

    private static long gapNs(ZoneSettings s) { return Math.max(1L, s.mboRunGapMs) * 1_000_000L; }

    private static long reloadNs(ZoneSettings s) { return Math.max(1L, s.mboIceReloadMs) * 1_000_000L; }

    private static long windowNs(ZoneSettings s) { return Math.max(1L, Math.round(s.mboIceWindowSec * 1e9)); }

    public synchronized int bookOrders() { return orders.size(); }

    public synchronized String diagnostics() {
        return "mbo[send=" + cSend + " replace=" + cReplace + " cancel=" + cCancel
                + " unknownReplace=" + cUnknownReplace + " unknownCancel=" + cUnknownCancel + " book=" + orders.size()
                + (ordersOverflowLogged ? " BOOK-OVERFLOW" : "") + "] "
                + "trades[n=" + cTrades + " zeroSize=" + cZeroSize + " aggId=" + cAggId + " passId=" + cPassId + " passIdInBook=" + cPassIdKnown
                + " execStart=" + cExecStart + " execEnd=" + cExecEnd + "] "
                + "stops[runs=" + cRunsClosed + " qualified=" + cRunsQualified + " emitted=" + cStopEmits
                + " sizeOk=" + cRunsSizeOk + " spanOk=" + cRunsSpanOk + " maxSize=" + Math.round(maxRunSize)
                + " maxSpan=" + maxRunSpan + "] "
                + "icebergs[refillCandidates=" + cRefillCandidates + " reloads=" + cReloads + " bookFirst=" + cReverse
                + " emitted=" + cIceEmits + " levels=" + levels.size() + " sequences=" + cEpisodes
                + " sequencesOk=" + cEpisodesOk + " maxSeqVol=" + Math.round(maxEpisodeVol) + "]";
    }
}
