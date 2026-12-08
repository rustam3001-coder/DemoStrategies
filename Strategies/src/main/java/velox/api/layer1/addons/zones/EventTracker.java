package velox.api.layer1.addons.zones;

import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * State machine for one event kind (STOP or ICEBERG).
 * IDLE -> POTENTIAL -> ACTIVE -> FROZEN (zone emitted, tracker returns to IDLE).
 * Not thread-safe by itself: all calls must come from the data thread (calls are synchronized anyway).
 */
public final class EventTracker {
    public enum State { IDLE, POTENTIAL, ACTIVE, FROZEN }

    private static final double EPS = 1e-3;

    private final Zone.Kind kind;
    private final Supplier<ZoneSettings> settings;
    private final DoubleSupplier atrLevels;
    private final Consumer<Zone> zoneSink;
    private final ZoneStore store;

    private State state = State.IDLE;
    private double decayVol;
    private long lastNs;
    private double peakDecayVol;
    private long startNs;
    private double startLevel;
    private double peakLevel;
    // counters since the build-up began (IDLE with volume > 0) up to the freeze
    private int stopCount, icebergCount;
    private long stopVol, icebergVol;

    public EventTracker(Zone.Kind kind, ZoneStore store, Supplier<ZoneSettings> settings, DoubleSupplier atrLevels,
            Consumer<Zone> zoneSink) {
        this.kind = kind;
        this.store = store;
        this.settings = settings;
        this.atrLevels = atrLevels;
        this.zoneSink = zoneSink;
    }

    public synchronized State getState() { return state; }

    /** Own-kind event: adds volume. */
    public synchronized void onOwnEvent(double level, int size, long nowNs) {
        ZoneSettings s = settings.get();
        if (size < minSizeOf(s, kind)) return;
        advance(nowNs);
        decayVol += size;
        count(kind, size);
        if (state == State.IDLE && decayVol >= thresholdOf(s, kind)) {
            state = State.POTENTIAL;
            startNs = nowNs;
            startLevel = level;
            peakLevel = level;
            peakDecayVol = decayVol;
        }
        if (state == State.POTENTIAL || state == State.ACTIVE) {
            peakDecayVol = Math.max(peakDecayVol, decayVol);
            if (Math.abs(level - startLevel) > Math.abs(peakLevel - startLevel)) peakLevel = level;
        }
    }

    /** Event of the other kind: only counted, never adds volume (zone statistics). */
    public synchronized void onForeignEvent(Zone.Kind other, int size, long nowNs) {
        if (size < minSizeOf(settings.get(), other)) return;
        advance(nowNs);
        if (state != State.IDLE || decayVol > EPS) count(other, size);
    }

    /** Must be called regularly (every trade) so decay / duration / freeze are evaluated even without new events. */
    public synchronized void advance(long nowNs) {
        ZoneSettings s = settings.get();
        if (lastNs != 0 && nowNs > lastNs) {
            double dtSec = (nowNs - lastNs) / 1e9;
            decayVol *= Math.exp(-Math.log(2) * dtSec / Math.max(0.1, s.halfLifeSec));
        }
        lastNs = nowNs;

        double resetLevel = s.resetRatioPct / 100.0 * peakDecayVol;
        if (state == State.POTENTIAL) {
            if (decayVol < resetLevel) {               // spike died before MinEventDuration -> discard
                reset();
            } else if ((nowNs - startNs) / 1e9 >= s.minEventDurationSec) {
                state = State.ACTIVE;
            }
        } else if (state == State.ACTIVE) {
            if (decayVol < resetLevel) freeze(nowNs);
        } else if (decayVol < EPS) {
            decayVol = 0;
            stopCount = icebergCount = 0;
            stopVol = icebergVol = 0;
        }
    }

    private static int minSizeOf(ZoneSettings s, Zone.Kind k) {
        return k == Zone.Kind.STOP ? s.stopMinEventSize : s.iceMinEventSize;
    }

    private static double thresholdOf(ZoneSettings s, Zone.Kind k) {
        return k == Zone.Kind.STOP ? s.stopStartVolumeThreshold : s.iceStartVolumeThreshold;
    }

    private void freeze(long nowNs) {
        state = State.FROZEN;
        double low = Math.min(startLevel, peakLevel);
        double high = Math.max(startLevel, peakLevel);
        Zone z = new Zone(store.nextId(), kind, startNs, low, high, atrLevels.getAsDouble(),
                stopCount, stopVol, icebergCount, icebergVol);
        zoneSink.accept(z);
        reset();
    }

    private void reset() {
        state = State.IDLE;
        decayVol = 0;
        peakDecayVol = 0;
        stopCount = icebergCount = 0;
        stopVol = icebergVol = 0;
    }

    private void count(Zone.Kind k, int size) {
        if (k == Zone.Kind.STOP) { stopCount++; stopVol += size; } else { icebergCount++; icebergVol += size; }
    }
}
