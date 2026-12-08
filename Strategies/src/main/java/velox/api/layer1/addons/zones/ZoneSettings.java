package velox.api.layer1.addons.zones;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/** All user settings of one instrument. Serialised as a small .properties file (also used for presets). */
public final class ZoneSettings {

    public enum LineKind {
        SOLID("Durchgezogen"), DASHED("Gestrichelt"), DOTTED("Gepunktet");

        public final String label;

        LineKind(String label) { this.label = label; }

        @Override
        public String toString() { return label; }
    }

    /** Where stop/iceberg events come from. */
    public enum EventSource {
        BROADCAST("Stops&Icebergs On-Chart (empfohlen)"), TRADES("Trade-Heuristik (Fallback)");

        public final String label;

        EventSource(String label) { this.label = label; }

        @Override
        public String toString() { return label; }
    }

    /** Colour (RGB without alpha), transparency in percent of opacity (0 = invisible, 100 = opaque) and line kind. */
    public static final class Style {
        public int rgb;
        public int alphaPct;
        public LineKind line;

        public Style(int rgb, int alphaPct, LineKind line) {
            this.rgb = rgb & 0xFFFFFF;
            this.alphaPct = Math.max(0, Math.min(100, alphaPct));
            this.line = line == null ? LineKind.SOLID : line;
        }

        public Style copy() { return new Style(rgb, alphaPct, line); }
    }

    public EventSource eventSource = EventSource.BROADCAST;
    public boolean enableStops = true;
    public boolean enableIcebergs = true;
    // separate thresholds per event type
    public int stopMinEventSize = 5;
    public double stopStartVolumeThreshold = 60;
    public int iceMinEventSize = 1;
    public double iceStartVolumeThreshold = 10;
    public double minEventDurationSec = 3;
    public double halfLifeSec = 5;
    public double resetRatioPct = 60;
    public int numAtrLines = 2;
    public int atrPeriod = 14;
    public int maxZones = 40;
    public boolean showInfoLabel = true;
    public int labelFontSize = 14;

    public Style stopZone = new Style(0xFF4646, 22, LineKind.SOLID);
    public Style icebergZone = new Style(0x468CFF, 22, LineKind.SOLID);
    public Style atrLine = new Style(0x78DC78, 75, LineKind.SOLID);
    public Style labelText = new Style(0xFFFFFF, 100, LineKind.SOLID);

    public ZoneSettings copy() {
        ZoneSettings s = new ZoneSettings();
        s.eventSource = eventSource;
        s.enableStops = enableStops;
        s.enableIcebergs = enableIcebergs;
        s.stopMinEventSize = stopMinEventSize;
        s.stopStartVolumeThreshold = stopStartVolumeThreshold;
        s.iceMinEventSize = iceMinEventSize;
        s.iceStartVolumeThreshold = iceStartVolumeThreshold;
        s.minEventDurationSec = minEventDurationSec;
        s.halfLifeSec = halfLifeSec;
        s.resetRatioPct = resetRatioPct;
        s.numAtrLines = numAtrLines;
        s.atrPeriod = atrPeriod;
        s.maxZones = maxZones;
        s.showInfoLabel = showInfoLabel;
        s.labelFontSize = labelFontSize;
        s.stopZone = stopZone.copy();
        s.icebergZone = icebergZone.copy();
        s.atrLine = atrLine.copy();
        s.labelText = labelText.copy();
        return s;
    }

    // ------------------------------------------------------------------ built-in presets

    /** Starting points only - not tuned on real data. Adjust to your feed. */
    public static ZoneSettings nqDefault() {
        ZoneSettings s = new ZoneSettings();
        s.stopMinEventSize = 5;
        s.stopStartVolumeThreshold = 60;
        s.iceMinEventSize = 1;
        s.iceStartVolumeThreshold = 10;
        return s;
    }

    public static ZoneSettings esDefault() {
        ZoneSettings s = new ZoneSettings();
        s.stopMinEventSize = 10;
        s.stopStartVolumeThreshold = 150;
        s.iceMinEventSize = 1;
        s.iceStartVolumeThreshold = 20;
        return s;
    }

    public static ZoneSettings presetFor(String alias) {
        String a = alias == null ? "" : alias.toUpperCase();
        if (a.startsWith("ES") || a.startsWith("MES")) return esDefault();
        return nqDefault();
    }

    // ------------------------------------------------------------------ properties (de)serialisation

    public Properties toProperties() {
        Properties p = new Properties();
        p.setProperty("eventSource", eventSource.name());
        p.setProperty("enableStops", "" + enableStops);
        p.setProperty("enableIcebergs", "" + enableIcebergs);
        p.setProperty("stopMinEventSize", "" + stopMinEventSize);
        p.setProperty("stopStartVolumeThreshold", "" + stopStartVolumeThreshold);
        p.setProperty("iceMinEventSize", "" + iceMinEventSize);
        p.setProperty("iceStartVolumeThreshold", "" + iceStartVolumeThreshold);
        p.setProperty("minEventDurationSec", "" + minEventDurationSec);
        p.setProperty("halfLifeSec", "" + halfLifeSec);
        p.setProperty("resetRatioPct", "" + resetRatioPct);
        p.setProperty("numAtrLines", "" + numAtrLines);
        p.setProperty("atrPeriod", "" + atrPeriod);
        p.setProperty("maxZones", "" + maxZones);
        p.setProperty("showInfoLabel", "" + showInfoLabel);
        p.setProperty("labelFontSize", "" + labelFontSize);
        putStyle(p, "stopZone", stopZone);
        putStyle(p, "icebergZone", icebergZone);
        putStyle(p, "atrLine", atrLine);
        putStyle(p, "labelText", labelText);
        return p;
    }

    /** Values missing or unreadable in {@code p} keep the value from {@code base}. */
    public static ZoneSettings fromProperties(Properties p, ZoneSettings base) {
        ZoneSettings s = base.copy();
        try {
            String v = p.getProperty("eventSource");
            if (v != null) s.eventSource = EventSource.valueOf(v.trim());
        } catch (RuntimeException ignored) { }
        s.enableStops = getBool(p, "enableStops", s.enableStops);
        s.enableIcebergs = getBool(p, "enableIcebergs", s.enableIcebergs);
        // old files had one shared value: it becomes the stop value, icebergs keep their own default
        int oldMin = getInt(p, "minEventSize", s.stopMinEventSize);
        double oldThr = getDouble(p, "startVolumeThreshold", s.stopStartVolumeThreshold);
        s.stopMinEventSize = Math.max(1, getInt(p, "stopMinEventSize", oldMin));
        s.stopStartVolumeThreshold = Math.max(1, getDouble(p, "stopStartVolumeThreshold", oldThr));
        s.iceMinEventSize = Math.max(1, getInt(p, "iceMinEventSize", s.iceMinEventSize));
        s.iceStartVolumeThreshold = Math.max(1, getDouble(p, "iceStartVolumeThreshold", s.iceStartVolumeThreshold));
        s.minEventDurationSec = Math.max(0, getDouble(p, "minEventDurationSec", s.minEventDurationSec));
        s.halfLifeSec = Math.max(0.1, getDouble(p, "halfLifeSec", s.halfLifeSec));
        s.resetRatioPct = Math.max(1, Math.min(99, getDouble(p, "resetRatioPct", s.resetRatioPct)));
        s.numAtrLines = Math.max(0, Math.min(6, getInt(p, "numAtrLines", s.numAtrLines)));
        s.atrPeriod = Math.max(1, getInt(p, "atrPeriod", s.atrPeriod));
        s.maxZones = Math.max(1, getInt(p, "maxZones", s.maxZones));
        s.showInfoLabel = getBool(p, "showInfoLabel", s.showInfoLabel);
        s.labelFontSize = Math.max(8, Math.min(40, getInt(p, "labelFontSize", s.labelFontSize)));
        s.stopZone = getStyle(p, "stopZone", s.stopZone);
        s.icebergZone = getStyle(p, "icebergZone", s.icebergZone);
        s.atrLine = getStyle(p, "atrLine", s.atrLine);
        s.labelText = getStyle(p, "labelText", s.labelText);
        return s;
    }

    private static void putStyle(Properties p, String key, Style st) {
        p.setProperty(key + ".rgb", Integer.toHexString(st.rgb));
        p.setProperty(key + ".alpha", "" + st.alphaPct);
        p.setProperty(key + ".line", st.line.name());
    }

    private static Style getStyle(Properties p, String key, Style def) {
        int rgb = def.rgb;
        int alpha = def.alphaPct;
        LineKind line = def.line;
        try {
            String v = p.getProperty(key + ".rgb");
            if (v != null) rgb = Integer.parseInt(v.trim(), 16) & 0xFFFFFF;
        } catch (RuntimeException ignored) { }
        alpha = getInt(p, key + ".alpha", alpha);
        try {
            String v = p.getProperty(key + ".line");
            if (v != null) line = LineKind.valueOf(v.trim());
        } catch (RuntimeException ignored) { }
        return new Style(rgb, alpha, line);
    }

    private static int getInt(Properties p, String key, int def) {
        try {
            String v = p.getProperty(key);
            return v == null ? def : (int) Math.round(Double.parseDouble(v.trim()));
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static double getDouble(Properties p, String key, double def) {
        try {
            String v = p.getProperty(key);
            return v == null ? def : Double.parseDouble(v.trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static boolean getBool(Properties p, String key, boolean def) {
        String v = p.getProperty(key);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }

    // ------------------------------------------------------------------ per-instrument persistence

    static Path configDir() {
        return Paths.get(System.getProperty("user.home"), "Bookmap", "Config", "zones-addon");
    }

    private static Path fileFor(String alias) {
        String safe = alias == null ? "default" : alias.replaceAll("[^A-Za-z0-9._-]", "_");
        return configDir().resolve(safe + ".properties");
    }

    public static ZoneSettings load(String alias) {
        ZoneSettings base = presetFor(alias);
        Path f = fileFor(alias);
        if (!Files.isRegularFile(f)) return base;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (IOException | RuntimeException e) {
            return base;
        }
        return fromProperties(p, base);
    }

    public void save(String alias) {
        try {
            Path f = fileFor(alias);
            Files.createDirectories(f.getParent());
            try (OutputStream out = Files.newOutputStream(f)) {
                toProperties().store(out, "Zones add-on settings for " + alias);
            }
        } catch (IOException | RuntimeException ignored) {
            // persistence is best-effort
        }
    }
}
