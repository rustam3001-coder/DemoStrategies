package velox.api.layer1.addons.zones;

import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Builds zones from spikes. One spike per (kind, side) = Buy/Sell Iceberg, Buy/Sell Stop.
 *
 * <ul>
 * <li>START: the first event of a kind/side while no spike of that kind/side is running. The event time is the start.</li>
 * <li>UPDATE: further events of the same kind/side inside the spike window add their volume.</li>
 * <li>END: the spike window (kind specific, "spike seconds") is over. Only now a zone can be made, and only if the summed
 *     volume reached the minimum value of that kind. No zone is created while a spike is still running.</li>
 * </ul>
 * The zone covers the highest and lowest price that was really traded between start and end (from the trade stream, plus
 * the price of the events themselves) - never a single price, never an estimate.
 *
 * This is a reconstruction from raw events. It is NOT the sub-chart's own spike result, which Bookmap does not hand out.
 */
public final class SpikeEngine {
    private static final int HISTORY_CAP = 400_000;

    private static final class Spike {
        long startNs;
        double volume;
        int count;
        double evLow = Double.POSITIVE_INFINITY;
        double evHigh = Double.NEGATIVE_INFINITY;
    }

    private final Supplier<ZoneSettings> settings;
    private final ZoneStore store;
    private final DoubleSupplier atrLevels;
    private final Spike[] active = new Spike[4];

    // trade history (ring buffer) to read the traded high/low of any past time range
    private long[] hist_t = new long[4096];
    private double[] hist_p = new double[4096];
    private int hHead;
    private int hSize;
    private long lastNs;

    // diagnostics
    private long cStarted, cEnded, cCreated, cMerged, cBelowMin, cNoPrice;

    public SpikeEngine(Supplier<ZoneSettings> settings, ZoneStore store, DoubleSupplier atrLevels) {
        this.settings = settings;
        this.store = store;
        this.atrLevels = atrLevels;
    }

    private static int index(Zone.Kind kind, Zone.Side side) { return kind.ordinal() * 2 + side.ordinal(); }

    /** Every real execution (size &gt; 0). Feeds the traded price history and ends spikes whose time is over. */
    public synchronized void onTrade(long timeNs, double level) {
        long now = tick(timeNs);
        record(now, level);
        endFinishedSpikes(now);
    }

    /**
     * One event of a spike.
     * @param size  volume in contracts
     * @param level price level of the event, NaN if unknown
     */
    public synchronized void onEvent(Zone.Kind kind, Zone.Side side, long timeNs, double size, double level) {
        ZoneSettings s = settings.get();
        long now = tick(timeNs);
        endFinishedSpikes(now);
        if (!s.enabled(kind) || size <= 0) return;
        int i = index(kind, side);
        Spike sp = active[i];
        if (sp == null) {
            sp = new Spike();
            sp.startNs = timeNs;
            active[i] = sp;
            cStarted++;
        } else if (timeNs < sp.startNs) {
            sp.startNs = timeNs;                      // late-delivered earlier part of the same spike
        }
        sp.volume += size;
        sp.count++;
        if (!Double.isNaN(level)) {
            sp.evLow = Math.min(sp.evLow, level);
            sp.evHigh = Math.max(sp.evHigh, level);
        }
    }

    /** Ends spikes whose window is over; call with the current time (also from MBO traffic). */
    public synchronized void advance(long nowNs) {
        endFinishedSpikes(tick(nowNs));
    }

    private long tick(long timeNs) {
        lastNs = Math.max(lastNs, timeNs);
        return lastNs;
    }

    private void endFinishedSpikes(long now) {
        ZoneSettings s = settings.get();
        for (Zone.Kind kind : Zone.Kind.values()) {
            long windowNs = Math.max(1L, Math.round(s.spikeSecFor(kind) * 1e9));
            for (Zone.Side side : Zone.Side.values()) {
                int i = index(kind, side);
                Spike sp = active[i];
                if (sp != null && now >= sp.startNs + windowNs) {
                    active[i] = null;
                    end(kind, side, sp, sp.startNs + windowNs, s);
                }
            }
        }
    }

    private void end(Zone.Kind kind, Zone.Side side, Spike sp, long endNs, ZoneSettings s) {
        cEnded++;
        if (!s.enabled(kind)) return;
        if (sp.volume < s.minValueFor(kind)) {
            cBelowMin++;
            return;
        }
        double lo = sp.evLow;
        double hi = sp.evHigh;
        for (int k = 0; k < hSize; k++) {
            int idx = (hHead + k) % hist_t.length;
            long t = hist_t[idx];
            if (t < sp.startNs) continue;
            if (t > endNs) break;
            lo = Math.min(lo, hist_p[idx]);
            hi = Math.max(hi, hist_p[idx]);
        }
        if (hi < lo) {          // no traded price at all in the spike window: no zone, nothing is guessed
            cNoPrice++;
            return;
        }
        long low = Math.round(lo);
        long high = Math.round(hi);
        Zone z = new Zone(store.nextId(), kind, side, false, sp.startNs, low, high, atrLevels.getAsDouble(), sp.count,
                Math.round(sp.volume));
        z.setInitialEnd(s.extendRight ? Zone.OPEN : endNs);
        if (store.addZone(z, s.autoCut, endNs)) cCreated++; else cMerged++;
    }

    private void record(long t, double price) {
        if (hSize == hist_t.length && hSize < HISTORY_CAP) grow();
        if (hSize == hist_t.length) {                 // cap reached: drop the oldest sample
            hHead = (hHead + 1) % hist_t.length;
            hSize--;
        }
        int idx = (hHead + hSize) % hist_t.length;
        hist_t[idx] = t;
        hist_p[idx] = price;
        hSize++;
        // keep only what a spike window can still need
        ZoneSettings s = settings.get();
        long keep = Math.round(Math.max(s.stopSpikeSec, s.iceSpikeSec) * 1e9) + 5_000_000_000L;
        while (hSize > 1 && hist_t[hHead] < t - keep) {
            hHead = (hHead + 1) % hist_t.length;
            hSize--;
        }
    }

    private void grow() {
        int n = Math.min(HISTORY_CAP, hist_t.length * 2);
        long[] nt = new long[n];
        double[] np = new double[n];
        for (int k = 0; k < hSize; k++) {
            int idx = (hHead + k) % hist_t.length;
            nt[k] = hist_t[idx];
            np[k] = hist_p[idx];
        }
        hist_t = nt;
        hist_p = np;
        hHead = 0;
    }

    public synchronized String diagnostics() {
        return "spikes[started=" + cStarted + " ended=" + cEnded + " zones=" + cCreated + " merged=" + cMerged
                + " belowMin=" + cBelowMin + " noPrice=" + cNoPrice + " history=" + hSize + "]";
    }
}
