package velox.api.layer1.addons.zones;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Thread-safe zone list. Written from the data thread, read from the UI thread. */
public final class ZoneSettings {
    private final CopyOnWriteArrayList<Zone> zones = new CopyOnWriteArrayList<>();
    private final AtomicLong version = new AtomicLong();
    private final AtomicLong ids = new AtomicLong();
    private volatile long selectedId = -1;

    public long nextId() { return ids.incrementAndGet(); }

    public void add(Zone z, int maxZones) {
        zones.add(z);
        while (zones.size() > Math.max(1, maxZones)) {
            Zone oldest = zones.get(0);
            zones.remove(oldest);
            if (oldest.id == selectedId) selectedId = -1;
        }
        version.incrementAndGet();
    }

    public void remove(long id) {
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
