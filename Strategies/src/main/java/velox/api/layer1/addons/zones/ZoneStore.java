package velox.api.layer1.addons.zones;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Thread-safe zone list. Written from the data threads and the UI thread, read from the UI thread. */
public final class ZoneStore {
    private final CopyOnWriteArrayList<Zone> zones = new CopyOnWriteArrayList<>();
    private final AtomicLong version = new AtomicLong();
    private final AtomicLong ids = new AtomicLong();
    private volatile long selectedId = -1;

    public long nextId() { return ids.incrementAndGet(); }

    public synchronized void add(Zone z, int maxZones) {
        zones.add(z);
        while (zones.size() > Math.max(1, maxZones)) {
            Zone oldest = zones.get(0);
            zones.remove(oldest);
            if (oldest.id == selectedId) selectedId = -1;
        }
        version.incrementAndGet();
    }

    /**
     * Adds the zone, unless a still auto-extending zone of the same origin lies at the same place
     * (overlapping or at most {@code slackLevels} away, combined height at most {@code maxHeightLevels}).
     * In that case the existing zone is widened instead, so one event never produces stacked duplicates.
     * Zones the user has cut are treated as closed and are never merged into.
     *
     * @return true if merged into an existing zone
     */
    public synchronized boolean addOrMerge(Zone z, int maxZones, double slackLevels, double maxHeightLevels) {
        for (int i = zones.size() - 1; i >= 0; i--) {
            Zone e = zones.get(i);
            if (e.origin != z.origin || !e.isAutoExtending()) continue;
            boolean near = z.lowLevel <= e.highLevel + slackLevels && z.highLevel >= e.lowLevel - slackLevels;
            double height = Math.max(e.highLevel, z.highLevel) - Math.min(e.lowLevel, z.lowLevel);
            if (near && height <= maxHeightLevels) {
                e.mergeFrom(z);
                version.incrementAndGet();
                return true;
            }
        }
        add(z, maxZones);
        return false;
    }

    public synchronized void remove(long id) {
        zones.removeIf(z -> z.id == id);
        if (selectedId == id) selectedId = -1;
        version.incrementAndGet();
    }

    public List<Zone> snapshot() { return zones; } // COW list: iteration is safe
    public long version() { return version.get(); }
    public void touch() { version.incrementAndGet(); }
    public long getSelectedId() { return selectedId; }
    public void setSelectedId(long id) { selectedId = id; version.incrementAndGet(); }
    public boolean hasAutoExtending() {
        for (Zone z : zones) if (z.isAutoExtending()) return true;
        return false;
    }
}
