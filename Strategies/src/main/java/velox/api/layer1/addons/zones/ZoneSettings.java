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
        AUTO("Automatisch (SIT, dann MBO, dann Heuristik)"), BROADCAST("Nur SIT On-Chart"),
        MBO("Nur eigene MBO-Erkennung"), TRADES("Nur Trade-Heuristik");

        public final String label;

        EventSource(String label) { this.label = label; }

        @Override
        public String toString() { return label; }
    }

    /** Two completely separate calculation methods; only the selected one runs. */
    public enum Mode {
        EXPONENTIAL("EXPONENTIAL"), RESET("RESET");

        public final String label;

        Mode(String label) { this.label = label; }

        @Override
        public String toString() { return label; }
    }

    /** Colour (RGB without alpha), opacity in percent (0 = invisible, 100 = opaque) and line kind. */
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

    public EventSource eventSource = EventSource.AUTO;
    public Mode mode = Mode.EXPONENTIAL;
    public boolean enableStops = true;
    public boolean enableIcebergs = true;

    /** Price cluster width in ticks. Activity is accumulated separately per cluster, never market-wide. */
    public int clusterTicks = 8;
    /** A cluster may trigger again only after its value fell below this share of the threshold ... */
    public double rearmPct = 50;
    /** ... and after this many seconds. */
    public double cooldownSec = 10;

    public int stopMinEventSize = 5;
    public int iceMinEventSize = 1;

    // EXPONENTIAL mode
    public double halfLifeSec = 5;
    public double stopExpThreshold = 60;
    public double iceExpThreshold = 10;

    // RESET mode
    public double resetWindowSec = 30;
    public double stopResetThreshold = 60;
    public double iceResetThreshold = 10;

    // own MBO detection (EventSource MBO, or AUTO without SIT)
    public int mboRunMinSize = 25;       // stop run: minimum contracts of one aggressor run
    public int mboRunMinLevels = 6;      // stop run: minimum price span in ticks (high - low + 1)
    public int mboRunGapMs = 50;         // stop run: pause that ends a run
    public int mboIceMinReloads = 3;     // iceberg: reloads before the first report
    public int mboIceReloadMs = 300;     // iceberg: max delay between execution and refill
    public double mboIceWindowSec = 5;   // iceberg: max pause between steps of one sequence

    public int numAtrLines = 2;
    public int atrPeriod = 14;
    public int maxZones = 40;
    public boolean showInfoLabel = true;
    public int labelFontSize = 14;

    public Style stopZone = new Style(0xFF4646, 22, LineKind.SOLID);
    public Style icebergZone = new Style(0x468CFF, 22, LineKind.SOLID);
    public Style atrLine = new Style(0x78DC78, 75, LineKind.SOLID);
    public Style labelText = new Style(0xFFFFFF, 100, LineKind.SOLID);

    public double thresholdFor(Zone.Kind kind) {
        if (mode == Mode.EXPONENTIAL) return kind == Zone.Kind.STOP ? stopExpThreshold : iceExpThreshold;
        return kind == Zone.Kind.STOP ? stopResetThreshold : iceResetThreshold;
    }

    public int minEventSizeFor(Zone.Kind kind) {
        return kind == Zone.Kind.STOP ? stopMinEventSize : iceMinEventSize;
    }

    public ZoneSettings copy() {
        ZoneSettings s = new ZoneSettings();
        s.eventSource = eventSource;
        s.mode = mode;
        s.enableStops = enableStops;
        s.enableIcebergs = enableIcebergs;
        s.clusterTicks = clusterTicks;
        s.rearmPct = rearmPct;
        s.cooldownSec = cooldownSec;
        s.stopMinEventSize = stopMinEventSize;
        s.iceMinEventSize = iceMinEventSize;
        s.halfLifeSec = halfLifeSec;
        s.stopExpThreshold = stopExpThreshold;
        s.iceExpThreshold = iceExpThreshold;
        s.resetWindowSec = resetWindowSec;
        s.stopResetThreshold = stopResetThreshold;
        s.iceResetThreshold = iceResetThreshold;
        s.mboRunMinSize = mboRunMinSize;
        s.mboRunMinLevels = mboRunMinLevels;
        s.mboRunGapMs = mboRunGapMs;
        s.mboIceMinReloads = mboIceMinReloads;
        s.mboIceReloadMs = mboIceReloadMs;
        s.mboIceWindowSec = mboIceWindowSec;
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
        s.clusterTicks = 8;          // 2 points
        s.stopMinEventSize = 5;
        s.stopExpThreshold = 60;
        s.stopResetThreshold = 60;
        s.iceMinEventSize = 1;
        s.iceExpThreshold = 10;
        s.iceResetThreshold = 10;
        s.mboRunMinSize = 25;        // assumption, not tuned
        s.mboRunMinLevels = 6;       // 1.5 points
        return s;
    }

    public static ZoneSettings esDefault() {
        ZoneSettings s = new ZoneSettings();
        s.clusterTicks = 4;          // 1 point
        s.stopMinEventSize = 10;
        s.stopExpThreshold = 150;
        s.stopResetThreshold = 150;
        s.iceMinEventSize = 1;
        s.iceExpThreshold = 20;
        s.iceResetThreshold = 20;
        s.mboRunMinSize = 50;        // assumption, not tuned
        s.mboRunMinLevels = 4;       // 1 point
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
        p.setProperty("mode", mode.name());
        p.setProperty("enableStops", "" + enableStops);
        p.setProperty("enableIcebergs", "" + enableIcebergs);
        p.setProperty("clusterTicks", "" + clusterTicks);
        p.setProperty("rearmPct", "" + rearmPct);
        p.setProperty("cooldownSec", "" + cooldownSec);
        p.setProperty("stopMinEventSize", "" + stopMinEventSize);
        p.setProperty("iceMinEventSize", "" + iceMinEventSize);
        p.setProperty("halfLifeSec", "" + halfLifeSec);
        p.setProperty("stopExpThreshold", "" + stopExpThreshold);
        p.setProperty("iceExpThreshold", "" + iceExpThreshold);
        p.setProperty("resetWindowSec", "" + resetWindowSec);
        p.setProperty("stopResetThreshold", "" + stopResetThreshold);
        p.setProperty("iceResetThreshold", "" + iceResetThreshold);
        p.setProperty("mboRunMinSize", "" + mboRunMinSize);
        p.setProperty("mboRunMinLevels", "" + mboRunMinLevels);
        p.setProperty("mboRunGapMs", "" + mboRunGapMs);
        p.setProperty("mboIceMinReloads", "" + mboIceMinReloads);
        p.setProperty("mboIceReloadMs", "" + mboIceReloadMs);
        p.setProperty("mboIceWindowSec", "" + mboIceWindowSec);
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
        s.eventSource = getEnum(p, "eventSource", EventSource.class, s.eventSource);
        s.mode = getEnum(p, "mode", Mode.class, s.mode);
        s.enableStops = getBool(p, "enableStops", s.enableStops);
        s.enableIcebergs = getBool(p, "enableIcebergs", s.enableIcebergs);
        s.clusterTicks = Math.max(1, getInt(p, "clusterTicks", s.clusterTicks));
        s.rearmPct = Math.max(1, Math.min(99, getDouble(p, "rearmPct", s.rearmPct)));
        s.cooldownSec = Math.max(0, getDouble(p, "cooldownSec", s.cooldownSec));
        s.halfLifeSec = Math.max(0.1, getDouble(p, "halfLifeSec", s.halfLifeSec));
        s.resetWindowSec = Math.max(1, getDouble(p, "resetWindowSec", s.resetWindowSec));
        s.mboRunMinSize = Math.max(1, getInt(p, "mboRunMinSize", s.mboRunMinSize));
        s.mboRunMinLevels = Math.max(1, getInt(p, "mboRunMinLevels", s.mboRunMinLevels));
        s.mboRunGapMs = Math.max(1, getInt(p, "mboRunGapMs", s.mboRunGapMs));
        s.mboIceMinReloads = Math.max(1, getInt(p, "mboIceMinReloads", s.mboIceMinReloads));
        s.mboIceReloadMs = Math.max(1, getInt(p, "mboIceReloadMs", s.mboIceReloadMs));
        s.mboIceWindowSec = Math.max(0.1, getDouble(p, "mboIceWindowSec", s.mboIceWindowSec));
        s.numAtrLines = Math.max(0, Math.min(6, getInt(p, "numAtrLines", s.numAtrLines)));
        s.atrPeriod = Math.max(1, getInt(p, "atrPeriod", s.atrPeriod));
        s.maxZones = Math.max(1, getInt(p, "maxZones", s.maxZones));
        s.showInfoLabel = getBool(p, "showInfoLabel", s.showInfoLabel);
        s.labelFontSize = Math.max(8, Math.min(40, getInt(p, "labelFontSize", s.labelFontSize)));

        // min sizes: older files had one shared value (it becomes the stop value)
        int oldMin = getInt(p, "minEventSize", s.stopMinEventSize);
        s.stopMinEventSize = Math.max(1, getInt(p, "stopMinEventSize", oldMin));
        s.iceMinEventSize = Math.max(1, getInt(p, "iceMinEventSize", s.iceMinEventSize));

        // thresholds: older files had "...StartVolumeThreshold" (used for the exponential accumulation)
        double oldStop = getDouble(p, "stopStartVolumeThreshold", getDouble(p, "startVolumeThreshold", Double.NaN));
        double oldIce = getDouble(p, "iceStartVolumeThreshold", Double.NaN);
        double stopBaseExp = Double.isNaN(oldStop) ? s.stopExpThreshold : oldStop;
        double iceBaseExp = Double.isNaN(oldIce) ? s.iceExpThreshold : oldIce;
        s.stopExpThreshold = Math.max(1, getDouble(p, "stopExpThreshold", stopBaseExp));
        s.iceExpThreshold = Math.max(1, getDouble(p, "iceExpThreshold", iceBaseExp));
        s.stopResetThreshold = Math.max(1, getDouble(p, "stopResetThreshold", s.stopResetThreshold));
        s.iceResetThreshold = Math.max(1, getDouble(p, "iceResetThreshold", s.iceResetThreshold));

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
        try {
            String v = p.getProperty(key + ".rgb");
            if (v != null) rgb = Integer.parseInt(v.trim(), 16) & 0xFFFFFF;
        } catch (RuntimeException ignored) { }
        int alpha = getInt(p, key + ".alpha", def.alphaPct);
        LineKind line = getEnum(p, key + ".line", LineKind.class, def.line);
        return new Style(rgb, alpha, line);
    }

    private static <E extends Enum<E>> E getEnum(Properties p, String key, Class<E> type, E def) {
        try {
            String v = p.getProperty(key);
            return v == null ? def : Enum.valueOf(type, v.trim());
        } catch (RuntimeException e) {
            return def;
        }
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
