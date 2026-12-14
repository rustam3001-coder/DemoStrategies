package velox.api.layer1.addons.zones;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.function.BooleanSupplier;

import velox.api.layer1.common.Log;

/** Everything that belongs to one instrument alias. Lives in a static map so it survives chart/add-on re-enable. */
public final class InstrumentState {
    private static final int DEDUP_CAPACITY = 8192;

    public final String alias;
    public final ZoneStore store = new ZoneStore();
    public volatile ZoneSettings settings;
    public volatile double pips = 1.0;            // price per level (tick size)
    public volatile double sizeMultiplier = 1.0;  // raw size / sizeMultiplier = contracts
    public volatile AtrCalculator atr;
    /** Whether the connection to Bookmap's Stops&Icebergs On-Chart add-on currently stands. */
    public volatile BooleanSupplier sitConnected = () -> false;
    public final EventTracker stopTracker;
    public final EventTracker icebergTracker;
    public final TradeEventDetector detector;
    public final MboEventDetector mbo;
    /** Sticky: set when the first MBO event of this instrument arrived (BMD data and some feeds never send any). */
    public volatile boolean mboSeen;
    private volatile boolean tradeInfoLogged;
    private int tradeSamplesLeft = 30;
    private volatile long lastDiagNs;
    public volatile long addonStartNs = System.currentTimeMillis() * 1_000_000L;

    private final Object lock = new Object();     // shared by both trackers (they read each other's statistics)
    private final LinkedHashSet<String> seenEvents = new LinkedHashSet<>();

    public InstrumentState(String alias) {
        this.alias = alias;
        this.settings = ZoneSettings.load(alias);
        this.atr = new AtrCalculator(settings.atrPeriod);
        this.stopTracker = new EventTracker(Zone.Kind.STOP, store, () -> settings, () -> atr.current(), lock);
        this.icebergTracker = new EventTracker(Zone.Kind.ICEBERG, store, () -> settings, () -> atr.current(), lock);
        this.stopTracker.setPeer(icebergTracker);
        this.icebergTracker.setPeer(stopTracker);
        // heuristic fallback: only active when the event source is set to TRADES
        this.detector = new TradeEventDetector((kind, level, size, now) -> {
            if (useHeuristic()) dispatch(kind, level, size, now);
        });
        this.mbo = new MboEventDetector(new MboEventDetector.Sink() {
            @Override
            public void onStopRun(double lowLevel, double highLevel, double endLevel, int contracts, boolean buy, long timeNs) {
                if (useMbo() && settings.enableStops) stopTracker.onRangeEvent(lowLevel, highLevel, endLevel, contracts, timeNs);
            }

            @Override
            public void onIceberg(double level, int contracts, boolean passiveIsBid, long timeNs) {
                if (useMbo() && settings.enableIcebergs) icebergTracker.onUnfilteredEvent(level, contracts, timeNs);
            }
        }, () -> settings, () -> sizeMultiplier);
    }

    /** AUTO: heuristic only while neither the SIT add-on is connected nor MBO data has been seen. */
    public boolean useHeuristic() {
        ZoneSettings.EventSource src = settings.eventSource;
        return src == ZoneSettings.EventSource.TRADES
                || (src == ZoneSettings.EventSource.AUTO && !sitConnected.getAsBoolean() && !mboSeen);
    }

    /** AUTO: own MBO detection when SIT is not connected and the feed delivers MBO events. */
    public boolean useMbo() {
        ZoneSettings.EventSource src = settings.eventSource;
        return src == ZoneSettings.EventSource.MBO
                || (src == ZoneSettings.EventSource.AUTO && !sitConnected.getAsBoolean() && mboSeen);
    }

    public boolean useBroadcast() {
        ZoneSettings.EventSource src = settings.eventSource;
        return src == ZoneSettings.EventSource.BROADCAST
                || (src == ZoneSettings.EventSource.AUTO && sitConnected.getAsBoolean());
    }

    private void dispatch(Zone.Kind kind, double level, int size, long now) {
        ZoneSettings s = settings;
        if (kind == Zone.Kind.STOP) {
            if (s.enableStops) stopTracker.onEvent(level, size, now);
        } else {
            if (s.enableIcebergs) icebergTracker.onEvent(level, size, now);
        }
    }

    /** True the first time a key is seen; repeated events (replays, resends) return false. */
    private boolean firstTime(String key) {
        synchronized (seenEvents) {
            if (!seenEvents.add(key)) return false;
            if (seenEvents.size() > DEDUP_CAPACITY) {
                Iterator<String> it = seenEvents.iterator();
                it.next();
                it.remove();
            }
            return true;
        }
    }

    /** Event from Bookmap's Stops&Icebergs On-Chart add-on (raw size as broadcast). */
    public void onBroadcastEvent(Zone.Kind kind, int priceLevel, int rawSize, long timeNs, String dedupKey) {
        if (!useBroadcast()) return;
        if (!firstTime(dedupKey)) return;
        int contracts = (int) Math.round(rawSize / Math.max(1e-9, sizeMultiplier));
        dispatch(kind, priceLevel, contracts, timeNs);
    }

    public void onTrade(double level, int size, boolean bidAggressor, long nowNs) {
        onTrade(level, size, bidAggressor, nowNs, null, null, false, false);
    }

    /** Trade with the order ids / execution flags of Bookmap's TradeInfo (all may be null/false depending on the feed). */
    public void onTrade(double level, int size, boolean bidAggressor, long nowNs, String aggressorOrderId,
            String passiveOrderId, boolean execStart, boolean execEnd) {
        atr.onTrade(nowNs, level);
        stopTracker.advance(nowNs);
        icebergTracker.advance(nowNs);
        detector.onTrade(level, size, bidAggressor, nowNs);
        mbo.onTrade(level, size, bidAggressor, aggressorOrderId, passiveOrderId, execStart, execEnd, nowNs);
        if (!tradeInfoLogged) {
            tradeInfoLogged = true;
            Log.info("ZonesAddon[" + alias + "]: first trade info aggressorOrderId=" + aggressorOrderId
                    + " passiveOrderId=" + passiveOrderId + " execStart=" + execStart + " execEnd=" + execEnd);
        }
        if (mboSeen && tradeSamplesLeft > 0) {
            tradeSamplesLeft--;
            Log.info("ZonesAddon[" + alias + "]: trade sample price=" + level + " size=" + size + " bidAggressor=" + bidAggressor
                    + " agg=" + aggressorOrderId + " passive=" + passiveOrderId + " start=" + execStart + " end=" + execEnd);
        }
        logDiagnostics(nowNs);
    }

    public void onMboSend(String orderId, boolean isBid, int price, int size, long nowNs) {
        if (!mboSeen) {
            mboSeen = true;
            Log.info("ZonesAddon[" + alias + "]: first MBO event received (own MBO detection available)");
        }
        mbo.onMboSend(orderId, isBid, price, size, nowNs);
    }

    public void onMboReplace(String orderId, int price, int size, long nowNs) {
        mbo.onMboReplace(orderId, price, size, nowNs);
    }

    public void onMboCancel(String orderId, long nowNs) {
        mbo.onMboCancel(orderId, nowNs);
    }

    /** One line per minute in the Bookmap log: lets you check which feed data the MBO detection really gets. */
    private void logDiagnostics(long nowNs) {
        if (!mboSeen || nowNs - lastDiagNs < 60_000_000_000L) return;
        lastDiagNs = nowNs;
        Log.info("ZonesAddon[" + alias + "]: " + mbo.diagnostics());
    }

    /** Replaces the settings of THIS instrument only, persists them and triggers a repaint. */
    public void applySettings(ZoneSettings s) {
        boolean periodChanged = s.atrPeriod != settings.atrPeriod;
        settings = s;
        if (periodChanged) atr = new AtrCalculator(s.atrPeriod);
        s.save(alias);
        store.touch();
    }
}
