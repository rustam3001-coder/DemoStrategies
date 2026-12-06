package velox.api.layer1.addons.zones;

/** Everything that belongs to one instrument alias. Lives in a static map so it survives chart/add-on re-enable. */
public final class InstrumentState {
    public final String alias;
    public final ZoneStore store = new ZoneStore();
    public volatile ZoneSettings settings;
    public volatile double pips = 1.0;          // price per level (tick size)
    public volatile double sizeMultiplier = 1.0; // raw size / sizeMultiplier = contracts
    public volatile AtrCalculator atr;
    public final EventTracker stopTracker;
    public final EventTracker icebergTracker;
    public final TradeEventDetector detector;
    public volatile long addonStartNs = System.currentTimeMillis() * 1_000_000L;

    public InstrumentState(String alias) {
        this.alias = alias;
        this.settings = ZoneSettings.load(alias);
        this.atr = new AtrCalculator(settings.atrPeriod);
        this.stopTracker = new EventTracker(Zone.Kind.STOP, store, () -> settings, () -> atr.current(),
                z -> store.add(z, settings.maxZones));
        this.icebergTracker = new EventTracker(Zone.Kind.ICEBERG, store, () -> settings, () -> atr.current(),
                z -> store.add(z, settings.maxZones));
        // heuristic fallback: only active when the event source is set to TRADES
        this.detector = new TradeEventDetector((kind, level, size, now) -> {
            if (settings.eventSource == ZoneSettings.EventSource.TRADES) dispatch(kind, level, size, now);
        });
    }

    private void dispatch(Zone.Kind kind, double level, int size, long now) {
        ZoneSettings s = settings;
        if (kind == Zone.Kind.STOP) {
            if (!s.enableStops) return;
            stopTracker.onOwnEvent(level, size, now);
            icebergTracker.onForeignEvent(kind, size, now);
        } else {
            if (!s.enableIcebergs) return;
            icebergTracker.onOwnEvent(level, size, now);
            stopTracker.onForeignEvent(kind, size, now);
        }
    }

    /** Event from Bookmap's Stops&Icebergs On-Chart add-on (raw size as broadcast). */
    public void onBroadcastEvent(Zone.Kind kind, int priceLevel, int rawSize, long timeNs) {
        if (settings.eventSource != ZoneSettings.EventSource.BROADCAST) return;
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
