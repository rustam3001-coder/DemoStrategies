package velox.api.layer1.addons.zones;

import java.util.HashMap;
import java.util.Map;

/**
 * HEURISTIC stop/iceberg classification from the plain trade stream.
 * The Bookmap MBO feed carries no "stop" or "iceberg" flag (neither does CME MDP3), so both kinds have to be
 * inferred. Replace this class with an MBO-based detector once you have decided on your detection rules;
 * everything downstream only needs {@link Sink#onEvent}.
 *
 *  STOP-like:    aggressive execution that trades THROUGH the previous trade price (price jump in aggressor direction).
 *  ICEBERG-like: >= ICEBERG_MIN_HITS executions at the same level and same aggressor side within ICEBERG_WINDOW.
 */
public final class TradeEventDetector {
    public interface Sink { void onEvent(Zone.Kind kind, double level, int size, long nowNs); }

    private static final int ICEBERG_MIN_HITS = 4;
    private static final long ICEBERG_WINDOW_NS = 3_000_000_000L;

    private final Sink sink;
    private double lastLevel = Double.NaN;
    private final Map<Long, long[]> hits = new HashMap<>(); // key -> {count, lastNs}

    public TradeEventDetector(Sink sink) { this.sink = sink; }

    public void onTrade(double level, int size, boolean bidAggressor, long nowNs) {
        if (!Double.isNaN(lastLevel)) {
            boolean through = bidAggressor ? level > lastLevel : level < lastLevel;
            if (through) sink.onEvent(Zone.Kind.STOP, level, size, nowNs);
        }
        lastLevel = level;

        long key = Math.round(level) * 2 + (bidAggressor ? 1 : 0);
        long[] h = hits.computeIfAbsent(key, k -> new long[] {0, nowNs});
        if (nowNs - h[1] > ICEBERG_WINDOW_NS) h[0] = 0;
        h[0]++;
        h[1] = nowNs;
        if (h[0] >= ICEBERG_MIN_HITS) sink.onEvent(Zone.Kind.ICEBERG, level, size, nowNs);

        if (hits.size() > 512) hits.entrySet().removeIf(e -> nowNs - e.getValue()[1] > ICEBERG_WINDOW_NS);
    }
}
