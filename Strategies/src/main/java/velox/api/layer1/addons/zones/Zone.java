package velox.api.layer1.addons.zones;

/**
 * A price zone. All coordinates are price levels (ticks) and nanosecond timestamps - never pixels.
 * The right edge is either OPEN (the zone extends to the right until something cuts it) or fixed at {@code endNs}.
 * {@code endManual} remembers that the trader set the edge by hand; the next automatic cut overrides it again.
 */
public final class Zone {
    public enum Kind { STOP, ICEBERG }

    public enum Side { BUY, SELL }

    public static final long OPEN = Long.MAX_VALUE;

    public final long id;
    public final Kind kind;
    public final Side side;
    /** true: drawn by the trader (F1-F4), false: created from a detected spike. */
    public final boolean manual;
    public final long startNs;
    /** ATR in price levels, frozen when the zone was created. */
    public final double frozenAtrLevels;

    public volatile double lowLevel;
    public volatile double highLevel;
    /** Events inside the spike (automatic zones) and their summed volume in contracts. */
    public volatile int count;
    public volatile long volume;

    private volatile long endNs = OPEN;
    private volatile boolean endManual;

    public Zone(long id, Kind kind, Side side, boolean manual, long startNs, double lowLevel, double highLevel,
            double frozenAtrLevels, int count, long volume) {
        this.id = id;
        this.kind = kind;
        this.side = side;
        this.manual = manual;
        this.startNs = startNs;
        this.lowLevel = Math.min(lowLevel, highLevel);
        this.highLevel = Math.max(lowLevel, highLevel);
        this.frozenAtrLevels = frozenAtrLevels;
        this.count = count;
        this.volume = volume;
    }

    public boolean isOpen() { return endNs == OPEN; }

    public boolean isEndManual() { return endManual; }

    /** Stored end (OPEN = Long.MAX_VALUE). */
    public long getEndNs() { return endNs; }

    /** Where the zone is DRAWN: an open zone reaches the right edge of the chart, a fixed one ends at its end. */
    public long displayEndNs(long rightEdgeNs) { return endNs == OPEN ? Math.max(startNs, rightEdgeNs) : endNs; }

    public long effectiveEndNs(long nowNs) { return endNs == OPEN ? Math.max(startNs, nowNs) : endNs; }

    /** Initial right edge of a new zone (no manual flag). */
    public void setInitialEnd(long end) { endNs = end == OPEN ? OPEN : Math.max(startNs, end); }

    /** The trader sets the right edge (drag, menu). Overrides the automatic end of this zone. */
    public void setManualEnd(long timeNs) {
        endNs = Math.max(startNs, timeNs);
        endManual = true;
    }

    /** The trader lets the zone extend to the right again. */
    public void setManualOpen() {
        endNs = OPEN;
        endManual = true;
    }

    /**
     * Automatic cut because a new zone appeared. The zone ends where the new zone starts; if the new zone starts before
     * this one (overlapping spikes) it ends at the moment the new zone was created. A zone that already ends earlier is
     * left alone. A manual extension is overridden. Never deletes or merges.
     *
     * @return true if the right edge changed
     */
    public boolean cutForNewZone(long newStartNs, long creationNs) {
        long cut = newStartNs > startNs ? newStartNs : Math.max(startNs, creationNs);
        if (cut < endNs) {
            endNs = cut;
            endManual = false;
            return true;
        }
        return false;
    }

    /** Changes the upper edge by whole ticks (never below the lower edge). */
    public void moveHigh(int ticks) { highLevel = Math.max(lowLevel, highLevel + ticks); }

    /** Changes the lower edge by whole ticks (never above the upper edge). */
    public void moveLow(int ticks) { lowLevel = Math.min(highLevel, lowLevel + ticks); }

    public String typeName() {
        return (side == Side.BUY ? "Buy " : "Sell ") + (kind == Kind.ICEBERG ? "Iceberg" : "Stop");
    }
}
