package velox.api.layer1.addons.zones;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.function.BooleanSupplier;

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
    }

    /** AUTO: heuristic only while there is no connection to the SIT add-on. */
    public boolean useHeuristic() {
        ZoneSettings.EventSource src = settings.eventSource;
        return src == ZoneSettings.EventSource.TRADES
                || (src == ZoneSettings.EventSource.AUTO && !sitConnected.getAsBoolean());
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
        atr.onTrade(nowNs, level);
        stopTracker.advance(nowNs);
        icebergTracker.advance(nowNs);
        detector.onTrade(level, size, bidAggressor, nowNs);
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
