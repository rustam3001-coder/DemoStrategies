package velox.api.layer1.addons.zones;

/** A frozen price zone. All coordinates are price levels (ticks) and nanosecond timestamps - never pixels. */
public final class TradeEventDetector {
    public enum Kind { STOP, ICEBERG }

    public final long id;
    public final Kind origin;
    public final long startTimeNs;
    public final double lowLevel;
    public final double highLevel;
    /** ATR in price levels, frozen at the moment the zone was closed. */
    public final double frozenAtrLevels;
    public final int stopCount;
    public final long stopVolume;
    public final int icebergCount;
    public final long icebergVolume;

    private volatile long endTimeNs;
    private volatile boolean autoExtending = true;

    public Zone(long id, Kind origin, long startTimeNs, double lowLevel, double highLevel, double frozenAtrLevels,
            int stopCount, long stopVolume, int icebergCount, long icebergVolume) {
        this.id = id;
        this.origin = origin;
        this.startTimeNs = startTimeNs;
        this.lowLevel = lowLevel;
        this.highLevel = highLevel;
        this.frozenAtrLevels = frozenAtrLevels;
        this.stopCount = stopCount;
        this.stopVolume = stopVolume;
        this.icebergCount = icebergCount;
        this.icebergVolume = icebergVolume;
        this.endTimeNs = startTimeNs;
    }

    public boolean isAutoExtending() { return autoExtending; }
    public long getEndTimeNs() { return endTimeNs; }

    public long effectiveEndNs(long nowNs) { return autoExtending ? Math.max(startTimeNs, nowNs) : endTimeNs; }

    /** Stops auto-extend and fixes the right edge. */
    public void cutAt(long timeNs) {
        endTimeNs = Math.max(startTimeNs, timeNs);
        autoExtending = false;
    }
}
