package velox.api.layer1.addons.zones;

/**
 * Live ATR built from trades, with immediate warm-up:
 * - during the first (still open) candle: its current high-low range
 * - after N closed candles: simple average of the TRs seen so far (1..N), then Wilder smoothing.
 * All values are in price levels (ticks). Candle length and period are configurable.
 */
public final class AtrCalculator {
    private final long candleNs;
    private final int period;
    private long bucket = Long.MIN_VALUE;
    private double high, low, close;
    private boolean hasPrevClose;
    private double prevClose;
    private int closedCount;
    private double atr;

    public AtrCalculator(int period) { this(period, 5); }

    public AtrCalculator(int period, int candleMinutes) {
        this.period = Math.max(1, period);
        this.candleNs = Math.max(1, candleMinutes) * 60L * 1_000_000_000L;
    }

    public int period() { return period; }

    public long candleMinutes() { return candleNs / 60_000_000_000L; }

    public synchronized void onTrade(long timeNs, double level) {
        long b = Math.floorDiv(timeNs, candleNs);
        if (bucket == Long.MIN_VALUE) {
            open(b, level);
        } else if (b != bucket) {
            closeCandle();
            open(b, level);
        } else {
            high = Math.max(high, level);
            low = Math.min(low, level);
            close = level;
        }
    }

    private void open(long b, double level) { bucket = b; high = low = close = level; }

    private void closeCandle() {
        double tr = high - low;
        if (hasPrevClose) tr = Math.max(tr, Math.max(Math.abs(high - prevClose), Math.abs(low - prevClose)));
        closedCount++;
        if (closedCount <= period) {
            atr = atr + (tr - atr) / closedCount;       // running mean of TR 1..N
        } else {
            atr = (atr * (period - 1) + tr) / period;    // Wilder smoothing
        }
        prevClose = close;
        hasPrevClose = true;
    }

    /** Current ATR in levels; never below 1 level so lines are always drawable. */
    public synchronized double current() {
        double v = closedCount == 0 ? (bucket == Long.MIN_VALUE ? 0 : high - low) : atr;
        return Math.max(1.0, v);
    }
}
