package velox.api.layer1.addons.zones;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/** Per-instrument settings, persisted as a small .properties file. */
public final class ZoneSettings {
    public int minEventSize = 5;
    public double startVolumeThreshold = 60;
    public double minEventDurationSec = 3;
    public double halfLifeSec = 5;
    public double resetRatioPct = 60;
    public int numAtrLines = 2;
    public int atrPeriod = 14;
    public int maxZones = 40;
    public boolean showInfoLabel = true;

    /** Starting points only - NOT tuned on real data. Adjust to your feed. */
    public static ZoneSettings presetFor(String alias) {
        ZoneSettings s = new ZoneSettings();
        String a = alias == null ? "" : alias.toUpperCase();
        if (a.startsWith("ES") || a.startsWith("MES")) {
            s.minEventSize = 10; s.startVolumeThreshold = 150;
        } else if (a.startsWith("NQ") || a.startsWith("MNQ")) {
            s.minEventSize = 5; s.startVolumeThreshold = 60;
        }
        return s;
    }

    private static Path fileFor(String alias) {
        String safe = alias == null ? "default" : alias.replaceAll("[^A-Za-z0-9._-]", "_");
        return Paths.get(System.getProperty("user.home"), "Bookmap", "Config", "zones-addon", safe + ".properties");
    }

    public static ZoneSettings load(String alias) {
        ZoneSettings s = presetFor(alias);
        Path f = fileFor(alias);
        if (!Files.isRegularFile(f)) return s;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
            s.minEventSize = Integer.parseInt(p.getProperty("minEventSize", "" + s.minEventSize));
            s.startVolumeThreshold = Double.parseDouble(p.getProperty("startVolumeThreshold", "" + s.startVolumeThreshold));
            s.minEventDurationSec = Double.parseDouble(p.getProperty("minEventDurationSec", "" + s.minEventDurationSec));
            s.halfLifeSec = Double.parseDouble(p.getProperty("halfLifeSec", "" + s.halfLifeSec));
            s.resetRatioPct = Double.parseDouble(p.getProperty("resetRatioPct", "" + s.resetRatioPct));
            s.numAtrLines = Integer.parseInt(p.getProperty("numAtrLines", "" + s.numAtrLines));
            s.atrPeriod = Integer.parseInt(p.getProperty("atrPeriod", "" + s.atrPeriod));
            s.maxZones = Integer.parseInt(p.getProperty("maxZones", "" + s.maxZones));
            s.showInfoLabel = Boolean.parseBoolean(p.getProperty("showInfoLabel", "" + s.showInfoLabel));
        } catch (IOException | RuntimeException e) {
            return presetFor(alias); // corrupt file -> fall back to preset
        }
        return s;
    }

    public void save(String alias) {
        Properties p = new Properties();
        p.setProperty("minEventSize", "" + minEventSize);
        p.setProperty("startVolumeThreshold", "" + startVolumeThreshold);
        p.setProperty("minEventDurationSec", "" + minEventDurationSec);
        p.setProperty("halfLifeSec", "" + halfLifeSec);
        p.setProperty("resetRatioPct", "" + resetRatioPct);
        p.setProperty("numAtrLines", "" + numAtrLines);
        p.setProperty("atrPeriod", "" + atrPeriod);
        p.setProperty("maxZones", "" + maxZones);
        p.setProperty("showInfoLabel", "" + showInfoLabel);
        try {
            Path f = fileFor(alias);
            Files.createDirectories(f.getParent());
            try (OutputStream out = Files.newOutputStream(f)) { p.store(out, "Zones add-on settings"); }
        } catch (IOException ignored) {
            // persistence is best-effort
        }
    }
}
