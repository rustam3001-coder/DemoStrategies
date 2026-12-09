package velox.api.layer1.addons.zones;

/** A price zone. All coordinates are price levels (ticks) and nanosecond timestamps - never pixels. */
public final class Zone {
    public enum Kind { STOP, ICEBERG }

    public final long id;
    public final Kind origin;
    public final long startTimeNs;
    /** ATR in price levels, frozen when the zone was created. */
    public final double frozenAtrLevels;

    // may grow when a later trigger is merged into this zone
    public volatile double lowLevel;
    public volatile double highLevel;
    public volatile int stopCount;
    public volatile long stopVolume;
    public volatile int icebergCount;
    public volatile long icebergVolume;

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

    /** Widens this zone by a later trigger at the same place; statistics only ever grow. */
    public synchronized void mergeFrom(Zone o) {
        lowLevel = Math.min(lowLevel, o.lowLevel);
        highLevel = Math.max(highLevel, o.highLevel);
        stopCount = Math.max(stopCount, o.stopCount);
        stopVolume = Math.max(stopVolume, o.stopVolume);
        icebergCount = Math.max(icebergCount, o.icebergCount);
        icebergVolume = Math.max(icebergVolume, o.icebergVolume);
    }
}
