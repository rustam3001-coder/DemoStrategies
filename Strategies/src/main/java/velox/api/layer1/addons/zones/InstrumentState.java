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
    public final SpikeEngine engine;
    public final MboEventDetector mbo;
    /** Sticky: set when the first MBO event of this instrument arrived (BMD data and some feeds never send any). */
    public volatile boolean mboSeen;
    private volatile boolean tradeInfoLogged;
    private int tradeSamplesLeft = 30;
    private volatile long lastDiagNs;
    public volatile long addonStartNs = System.currentTimeMillis() * 1_000_000L;

    private final LinkedHashSet<String> seenEvents = new LinkedHashSet<>();

    public InstrumentState(String alias) {
        this.alias = alias;
        this.settings = ZoneSettings.load(alias);
        this.atr = new AtrCalculator(settings.atrPeriod, settings.atrMinutes);
        this.engine = new SpikeEngine(() -> settings, store, () -> atr.current());
        this.mbo = new MboEventDetector(new MboEventDetector.Sink() {
            @Override
            public void onStopRun(double lowLevel, double highLevel, double endLevel, int contracts, boolean buy,
                    long startNs, long endNs) {
                if (useMbo()) engine.onEvent(Zone.Kind.STOP, buy ? Zone.Side.BUY : Zone.Side.SELL, startNs, contracts, endLevel);
            }

            @Override
            public void onIceberg(double level, int contracts, int reloads, boolean passiveIsBid, long timeNs) {
                if (useMbo()) engine.onEvent(Zone.Kind.ICEBERG, passiveIsBid ? Zone.Side.BUY : Zone.Side.SELL, timeNs,
                        contracts, level);
            }
        }, () -> settings, () -> sizeMultiplier);
    }

    /** AUTO: SI while the SI connection stands, otherwise own MBO detection once the feed delivered MBO events. */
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

    /**
     * Event from Bookmap's Stops&Icebergs On-Chart add-on (raw size as broadcast). The side is taken from the event's
     * isBid flag: Buy Stop / Buy Iceberg when true. (Assumption - to be checked against real SI data.)
     */
    public void onBroadcastEvent(Zone.Kind kind, int priceLevel, int rawSize, boolean isBid, long timeNs, String dedupKey) {
        if (!useBroadcast()) return;
        if (!firstTime(dedupKey)) return;
        double contracts = rawSize / Math.max(1e-9, sizeMultiplier);
        engine.onEvent(kind, isBid ? Zone.Side.BUY : Zone.Side.SELL, timeNs, contracts, priceLevel);
    }

    /** Trade with the order ids / execution flags of Bookmap's TradeInfo (ids may be null depending on the feed). */
    public void onTrade(double level, int size, boolean bidAggressor, long nowNs, String aggressorOrderId,
            String passiveOrderId, boolean execStart, boolean execEnd) {
        atr.onTrade(nowNs, level);
        if (size > 0) engine.onTrade(nowNs, level);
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
        engine.advance(nowNs);
    }

    public void onMboReplace(String orderId, int price, int size, long nowNs) {
        mbo.onMboReplace(orderId, price, size, nowNs);
    }

    public void onMboCancel(String orderId, long nowNs) {
        mbo.onMboCancel(orderId, nowNs);
    }

    /** One line per minute in the Bookmap log: lets you check which feed data the detection really gets. */
    private void logDiagnostics(long nowNs) {
        if (nowNs - lastDiagNs < 60_000_000_000L) return;
        lastDiagNs = nowNs;
        Log.info("ZonesAddon[" + alias + "]: " + (mboSeen ? mbo.diagnostics() + " " : "") + engine.diagnostics());
    }

    /** Replaces the settings of THIS instrument only and saves them. */
    public void applySettings(ZoneSettings s) {
        this.settings = s;
        if (atr.period() != s.atrPeriod || atr.candleMinutes() != s.atrMinutes) {
            this.atr = new AtrCalculator(s.atrPeriod, s.atrMinutes);
        }
        s.save(alias);
        store.touch();
    }
}
