package velox.api.layer1.addons.zones;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Activity tracker for ONE event kind (stop or iceberg). It keeps a separate state per price cluster
 * (bucket = {@code clusterTicks} ticks wide), never one market-wide sum.
 *
 * Two completely separate calculation methods, only the selected one runs:
 * <ul>
 * <li>EXPONENTIAL: value = value * 2^(-dt/halfLife) + size, evaluated lazily per bucket.</li>
 * <li>RESET: plain sum per bucket inside fixed windows aligned to multiples of the window length; the sum
 *     starts again at 0 in every new window.</li>
 * </ul>
 * A zone is triggered when the activity of a bucket plus its two neighbours reaches the threshold (edge trigger):
 * the cluster must fall below {@code rearmPct} of the threshold and the cooldown must have passed before it can
 * trigger again. Triggers at the same place are merged into the existing zone instead of stacking a new one.
 *
 * All calls are synchronized on the lock shared by both trackers of an instrument.
 */
public final class EventTracker {
    private static final double EPS = 1e-6;
    private static final long PRUNE_INTERVAL_NS = 1_000_000_000L;

    private static final class Bucket {
        double value;          // EXPONENTIAL: decayed value at lastNs. RESET: sum inside the current window
        long lastNs;
        long windowId = Long.MIN_VALUE;
        long firstNs;          // when the current accumulation started
        int count;             // events that contributed to the current accumulation
        long volume;
        double minLevel = Double.POSITIVE_INFINITY;
        double maxLevel = Double.NEGATIVE_INFINITY;
        boolean armed = true;
        long cooldownUntilNs;

        void resetAccumulation() {
            value = 0;
            count = 0;
            volume = 0;
            minLevel = Double.POSITIVE_INFINITY;
            maxLevel = Double.NEGATIVE_INFINITY;
        }
    }

    private final Zone.Kind kind;
    private final ZoneStore store;
    private final Supplier<ZoneSettings> settings;
    private final DoubleSupplier atrLevels;
    private final Object lock;
    private EventTracker peer;

    private final Map<Long, Bucket> buckets = new HashMap<>();
    private ZoneSettings.Mode activeMode;
    private int activeCluster = -1;
    private long lastNs;
    private long lastPruneNs;

    public EventTracker(Zone.Kind kind, ZoneStore store, Supplier<ZoneSettings> settings, DoubleSupplier atrLevels,
            Object lock) {
        this.kind = kind;
        this.store = store;
        this.settings = settings;
        this.atrLevels = atrLevels;
        this.lock = lock;
    }

    /** The tracker of the other kind, only used to fill the other half of a zone's statistics. */
    public void setPeer(EventTracker peer) { this.peer = peer; }

    public int bucketCount() {
        synchronized (lock) { return buckets.size(); }
    }

    /** Own-kind event. Events below the minimum size are ignored. */
    public void onEvent(double level, int size, long nowNs) {
        synchronized (lock) {
            if (size < settings.get().minEventSizeFor(kind)) return;
            accept(level, level, level, size, nowNs);
        }
    }

    /**
     * Event without the per-event minimum size. Used by the MBO detector: iceberg refills are small one by one, and a
     * stop run has already passed its own size/level test in the detector.
     */
    public void onUnfilteredEvent(double level, int size, long nowNs) {
        synchronized (lock) {
            accept(level, level, level, size, nowNs);
        }
    }

    /** Like {@link #onUnfilteredEvent}, for an event that covers the levels {@code lowLevel..highLevel}; the volume counts at {@code atLevel}. */
    public void onRangeEvent(double lowLevel, double highLevel, double atLevel, int size, long nowNs) {
        synchronized (lock) {
            accept(lowLevel, highLevel, atLevel, size, nowNs);
        }
    }

    /** Caller holds the lock. */
    private void accept(double lowLevel, double highLevel, double atLevel, int size, long nowNs) {
        ZoneSettings s = settings.get();
        syncConfig(s);
        long now = Math.max(nowNs, lastNs);
        lastNs = now;

        long b = bucketOf(atLevel, s.clusterTicks);
        Bucket bk = buckets.computeIfAbsent(b, k -> new Bucket());
        touch(bk, now, s);
        if (bk.count == 0) bk.firstNs = now;
        bk.value += size;
        bk.count++;
        bk.volume += size;
        bk.minLevel = Math.min(bk.minLevel, lowLevel);
        bk.maxLevel = Math.max(bk.maxLevel, highLevel);

        // the new volume also belongs to the clusters centred on the neighbouring buckets
        for (long c = b - 1; c <= b + 1; c++) {
            if (evaluate(c, now, s)) break;
        }
        maybePrune(now, s);
    }

    /** Housekeeping, called regularly (every trade): re-arm clusters and drop empty buckets. */
    public void advance(long nowNs) {
        synchronized (lock) {
            ZoneSettings s = settings.get();
            syncConfig(s);
            long now = Math.max(nowNs, lastNs);
            lastNs = now;
            maybePrune(now, s);
        }
    }

    /** Count and volume of live events in clusters that overlap [lowLevel, highLevel]. */
    public long[] statsInRange(double lowLevel, double highLevel) {
        synchronized (lock) {
            ZoneSettings s = settings.get();
            long cnt = 0;
            long vol = 0;
            for (Map.Entry<Long, Bucket> e : buckets.entrySet()) {
                Bucket bk = e.getValue();
                if (bk.count == 0 || valueAt(bk, lastNs, s) <= EPS) continue;
                double bLow = e.getKey() * (double) s.clusterTicks;
                double bHigh = bLow + s.clusterTicks - 1;
                if (bHigh >= lowLevel && bLow <= highLevel) {
                    cnt += bk.count;
                    vol += bk.volume;
                }
            }
            return new long[] {cnt, vol};
        }
    }

    // ------------------------------------------------------------------ internals

    /** Switching mode or cluster width starts the active calculation from a clean state; zones stay. */
    private void syncConfig(ZoneSettings s) {
        if (activeMode != s.mode || activeCluster != s.clusterTicks) {
            buckets.clear();
            activeMode = s.mode;
            activeCluster = s.clusterTicks;
        }
    }

    private static long bucketOf(double level, int clusterTicks) {
        return Math.floorDiv(Math.round(level), (long) clusterTicks);
    }

    private static long windowNs(ZoneSettings s) {
        return Math.max(1L, Math.round(s.resetWindowSec * 1e9));
    }

    /** Brings the bucket's stored state up to date with {@code now} (decay or window change). */
    private void touch(Bucket bk, long now, ZoneSettings s) {
        if (s.mode == ZoneSettings.Mode.EXPONENTIAL) {
            if (bk.lastNs != 0 && now > bk.lastNs) {
                bk.value *= Math.pow(2.0, -((now - bk.lastNs) / 1e9) / Math.max(0.1, s.halfLifeSec));
            }
            bk.lastNs = now;
            if (bk.value < EPS) bk.resetAccumulation();
        } else {
            long id = Math.floorDiv(now, windowNs(s));
            if (id != bk.windowId) {
                bk.windowId = id;
                bk.resetAccumulation();
            }
            bk.lastNs = now;
        }
    }

    /** Value of the bucket at {@code now} without changing it. */
    private double valueAt(Bucket bk, long now, ZoneSettings s) {
        if (s.mode == ZoneSettings.Mode.EXPONENTIAL) {
            if (bk.lastNs == 0 || now <= bk.lastNs) return bk.value;
            return bk.value * Math.pow(2.0, -((now - bk.lastNs) / 1e9) / Math.max(0.1, s.halfLifeSec));
        }
        return Math.floorDiv(now, windowNs(s)) == bk.windowId ? bk.value : 0;
    }

    /** Activity of the cluster centred on bucket {@code c}: that bucket plus its two neighbours. */
    private double clusterValue(long c, long now, ZoneSettings s) {
        double v = 0;
        for (long k = c - 1; k <= c + 1; k++) {
            Bucket bk = buckets.get(k);
            if (bk != null) v += valueAt(bk, now, s);
        }
        return v;
    }

    /** @return true if a zone was triggered */
    private boolean evaluate(long c, long now, ZoneSettings s) {
        Bucket bk = buckets.get(c);
        if (bk == null) return false;
        double threshold = s.thresholdFor(kind);
        double cv = clusterValue(c, now, s);
        if (!bk.armed) {
            if (cv < s.rearmPct / 100.0 * threshold && now >= bk.cooldownUntilNs) bk.armed = true;
            return false;
        }
        if (cv >= threshold && now >= bk.cooldownUntilNs) {
            trigger(c, now, s);
            return true;
        }
        return false;
    }

    private void trigger(long c, long now, ZoneSettings s) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        long first = Long.MAX_VALUE;
        int cnt = 0;
        long vol = 0;
        for (long k = c - 1; k <= c + 1; k++) {
            Bucket bk = buckets.get(k);
            if (bk == null || bk.count == 0 || valueAt(bk, now, s) <= EPS) continue;
            lo = Math.min(lo, bk.minLevel);
            hi = Math.max(hi, bk.maxLevel);
            first = Math.min(first, bk.firstNs);
            cnt += bk.count;
            vol += bk.volume;
        }
        if (hi < lo) return;
        int low = (int) Math.floor(lo);
        int high = (int) Math.ceil(hi);

        long[] other = peer == null ? new long[] {0, 0} : peer.statsInRange(low, high);
        boolean stop = kind == Zone.Kind.STOP;
        Zone z = new Zone(store.nextId(), kind, first == Long.MAX_VALUE ? now : first, low, high, atrLevels.getAsDouble(),
                stop ? cnt : (int) other[0], stop ? vol : other[1],
                stop ? (int) other[0] : cnt, stop ? other[1] : vol);
        double slack = s.clusterTicks;
        double maxHeight = 4.0 * 3 * s.clusterTicks;
        store.addOrMerge(z, s.maxZones, slack, maxHeight);

        long cooldownNs = Math.round(s.cooldownSec * 1e9);
        for (long k = c - 1; k <= c + 1; k++) {
            Bucket bk = buckets.get(k);
            if (bk != null) {
                bk.armed = false;
                bk.cooldownUntilNs = now + cooldownNs;
            }
        }
    }

    private void maybePrune(long now, ZoneSettings s) {
        if (now - lastPruneNs < PRUNE_INTERVAL_NS) return;
        lastPruneNs = now;
        double threshold = s.thresholdFor(kind);
        Iterator<Map.Entry<Long, Bucket>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Bucket> e = it.next();
            Bucket bk = e.getValue();
            if (!bk.armed && now >= bk.cooldownUntilNs
                    && clusterValue(e.getKey(), now, s) < s.rearmPct / 100.0 * threshold) {
                bk.armed = true;
            }
            if (bk.armed && now >= bk.cooldownUntilNs && valueAt(bk, now, s) < EPS) it.remove();
        }
    }
}
