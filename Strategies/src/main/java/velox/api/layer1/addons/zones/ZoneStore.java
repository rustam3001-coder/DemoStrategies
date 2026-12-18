package velox.api.layer1.addons.zones;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe zone list. Written from the data threads and the UI thread, read from the UI thread.
 * Zones are never removed automatically - only {@link #remove(long)} deletes one.
 */
public final class ZoneStore {
    private final CopyOnWriteArrayList<Zone> zones = new CopyOnWriteArrayList<>();
    private final AtomicLong version = new AtomicLong();
    private final AtomicLong ids = new AtomicLong();
    private volatile long selectedId = -1;

    public long nextId() { return ids.incrementAndGet(); }

    /**
     * Adds a new zone.
     * <ul>
     * <li>Merge (automatic zones only): if a zone with the same kind, side and EXACTLY the same upper and lower edge is
     *     still open to the right, no new zone is made; the open zone just takes over the statistics.</li>
     * <li>Otherwise, when {@code autoCut} is on, every existing zone (automatic and manual, every kind) is cut where the
     *     new zone starts. Cutting never deletes and never merges.</li>
     * </ul>
     *
     * @param creationNs time at which the zone came into existence (end of the spike / moment of drawing)
     * @return true if the zone was added, false if it was merged into an existing open zone
     */
    public synchronized boolean addZone(Zone z, boolean autoCut, long creationNs) {
        if (!z.manual) {
            for (Zone e : zones) {
                if (e.kind == z.kind && e.side == z.side && e.isOpen()
                        && e.lowLevel == z.lowLevel && e.highLevel == z.highLevel) {
                    e.count += z.count;
                    e.volume += z.volume;
                    version.incrementAndGet();
                    return false;
                }
            }
        }
        if (autoCut) {
            for (Zone e : zones) e.cutForNewZone(z.startNs, creationNs);
        }
        zones.add(z);
        version.incrementAndGet();
        return true;
    }

    public synchronized void remove(long id) {
        zones.removeIf(z -> z.id == id);
        if (selectedId == id) selectedId = -1;
        version.incrementAndGet();
    }

    public List<Zone> snapshot() { return zones; } // COW list: iteration is safe

    public Zone byId(long id) {
        for (Zone z : zones) if (z.id == id) return z;
        return null;
    }

    public long version() { return version.get(); }

    public void touch() { version.incrementAndGet(); }

    public long getSelectedId() { return selectedId; }

    public void setSelectedId(long id) {
        selectedId = id;
        version.incrementAndGet();
    }

    public boolean hasOpenZone() {
        for (Zone z : zones) if (z.isOpen()) return true;
        return false;
    }
}
