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
        AUTO("Automatisch (SI, sonst eigene MBO-Erkennung)"), BROADCAST("Nur SI (Stops&Icebergs On-Chart)"),
        MBO("Nur eigene MBO-Erkennung (Näherung)");

        public final String label;

        EventSource(String label) { this.label = label; }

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
    public boolean enableStops = true;
    public boolean enableIcebergs = true;

    /** Minimum summed volume (contracts) of a spike; separate for stops and icebergs. */
    public int stopMinValue = 100;
    public int iceMinValue = 100;
    /** Spike duration in seconds (like the reset time of the sub-chart); separate for stops and icebergs. */
    public double stopSpikeSec = 3;
    public double iceSpikeSec = 30;

    /** A new zone cuts all existing zones at its start. */
    public boolean autoCut = true;
    /** New automatic zones extend to the right until a later zone cuts them (false: they end with their spike). */
    public boolean extendRight = true;

    /** Key names (as KeyEvent.getKeyText shows them) that arm manual drawing. */
    public String keyBuyIceberg = "F1";
    public String keySellIceberg = "F2";
    public String keyBuyStop = "F3";
    public String keySellStop = "F4";

    // own MBO detection (approximation, only used when no SI data is available)
    public int mboRunMinLevels = 6;      // stop run: minimum price span in ticks (high - low + 1)
    public int mboRunGapMs = 50;         // stop run: pause that ends a run
    public int mboIceMinReloads = 3;     // iceberg: reloads before the first report
    public int mboIceReloadMs = 300;     // iceberg: max delay between execution and refill
    public double mboIceWindowSec = 5;   // iceberg: max pause between steps of one sequence

    public boolean atrEnabled = true;
    public int atrMinutes = 5;
    public int atrPeriod = 14;
    /** ATR line distances as multiples of the ATR, e.g. "1, 2" = two lines per side. */
    public String atrMultipliers = "1, 2";

    public boolean showInfoLabel = true;
    public int labelFontSize = 14;
    /** Border thickness of zones and thickness of ATR lines in pixels. */
    public int zoneLineWidth = 1;
    public int atrLineWidth = 1;

    /** Colour and opacity per kind (blue = iceberg, pink = stop). The line kind is decided by the side, see below. */
    public Style stopZone = new Style(0xFF4FA3, 22, LineKind.SOLID);
    public Style icebergZone = new Style(0x468CFF, 22, LineKind.SOLID);
    public LineKind buyLine = LineKind.SOLID;
    public LineKind sellLine = LineKind.DASHED;
    public Style atrLine = new Style(0x78DC78, 75, LineKind.SOLID);
    public Style labelText = new Style(0xFFFFFF, 100, LineKind.SOLID);

    public int minValueFor(Zone.Kind kind) { return kind == Zone.Kind.STOP ? stopMinValue : iceMinValue; }

    public double spikeSecFor(Zone.Kind kind) { return kind == Zone.Kind.STOP ? stopSpikeSec : iceSpikeSec; }

    public boolean enabled(Zone.Kind kind) { return kind == Zone.Kind.STOP ? enableStops : enableIcebergs; }

    public LineKind lineFor(Zone.Side side) { return side == Zone.Side.BUY ? buyLine : sellLine; }

    /** Parsed ATR multipliers; invalid parts are skipped, at most 8, each in (0, 50]. */
    public double[] atrMultiplierValues() {
        java.util.List<Double> out = new java.util.ArrayList<>();
        for (String part : atrMultipliers.split("[,; ]+")) {
            if (part.trim().isEmpty()) continue;
            try {
                double v = Double.parseDouble(part.trim().replace(',', '.'));
                if (v > 0 && v <= 50 && out.size() < 8) out.add(v);
            } catch (NumberFormatException ignored) { }
        }
        double[] r = new double[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    public ZoneSettings copy() {
        ZoneSettings s = new ZoneSettings();
        s.eventSource = eventSource;
        s.enableStops = enableStops;
        s.enableIcebergs = enableIcebergs;
        s.stopMinValue = stopMinValue;
        s.iceMinValue = iceMinValue;
        s.stopSpikeSec = stopSpikeSec;
        s.iceSpikeSec = iceSpikeSec;
        s.autoCut = autoCut;
        s.extendRight = extendRight;
        s.keyBuyIceberg = keyBuyIceberg;
        s.keySellIceberg = keySellIceberg;
        s.keyBuyStop = keyBuyStop;
        s.keySellStop = keySellStop;
        s.mboRunMinLevels = mboRunMinLevels;
        s.mboRunGapMs = mboRunGapMs;
        s.mboIceMinReloads = mboIceMinReloads;
        s.mboIceReloadMs = mboIceReloadMs;
        s.mboIceWindowSec = mboIceWindowSec;
        s.atrEnabled = atrEnabled;
        s.atrMinutes = atrMinutes;
        s.atrPeriod = atrPeriod;
        s.atrMultipliers = atrMultipliers;
        s.showInfoLabel = showInfoLabel;
        s.labelFontSize = labelFontSize;
        s.zoneLineWidth = zoneLineWidth;
        s.atrLineWidth = atrLineWidth;
        s.stopZone = stopZone.copy();
        s.icebergZone = icebergZone.copy();
        s.buyLine = buyLine;
        s.sellLine = sellLine;
        s.atrLine = atrLine.copy();
        s.labelText = labelText.copy();
        return s;
    }

    // ------------------------------------------------------------------ built-in presets

    /** Starting points only - not tuned on real data. Adjust to your feed. */
    public static ZoneSettings nqDefault() {
        ZoneSettings s = new ZoneSettings();
        s.mboRunMinLevels = 6;       // 1.5 points
        return s;
    }

    public static ZoneSettings esDefault() {
        ZoneSettings s = new ZoneSettings();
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
        p.setProperty("enableStops", "" + enableStops);
        p.setProperty("enableIcebergs", "" + enableIcebergs);
        p.setProperty("stopMinValue", "" + stopMinValue);
        p.setProperty("iceMinValue", "" + iceMinValue);
        p.setProperty("stopSpikeSec", "" + stopSpikeSec);
        p.setProperty("iceSpikeSec", "" + iceSpikeSec);
        p.setProperty("autoCut", "" + autoCut);
        p.setProperty("extendRight", "" + extendRight);
        p.setProperty("keyBuyIceberg", keyBuyIceberg);
        p.setProperty("keySellIceberg", keySellIceberg);
        p.setProperty("keyBuyStop", keyBuyStop);
        p.setProperty("keySellStop", keySellStop);
        p.setProperty("mboRunMinLevels", "" + mboRunMinLevels);
        p.setProperty("mboRunGapMs", "" + mboRunGapMs);
        p.setProperty("mboIceMinReloads", "" + mboIceMinReloads);
        p.setProperty("mboIceReloadMs", "" + mboIceReloadMs);
        p.setProperty("mboIceWindowSec", "" + mboIceWindowSec);
        p.setProperty("atrEnabled", "" + atrEnabled);
        p.setProperty("atrMinutes", "" + atrMinutes);
        p.setProperty("atrPeriod", "" + atrPeriod);
        p.setProperty("atrMultipliers", atrMultipliers);
        p.setProperty("showInfoLabel", "" + showInfoLabel);
        p.setProperty("labelFontSize", "" + labelFontSize);
        p.setProperty("zoneLineWidth", "" + zoneLineWidth);
        p.setProperty("atrLineWidth", "" + atrLineWidth);
        p.setProperty("buyLine", buyLine.name());
        p.setProperty("sellLine", sellLine.name());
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
        s.enableStops = getBool(p, "enableStops", s.enableStops);
        s.enableIcebergs = getBool(p, "enableIcebergs", s.enableIcebergs);
        s.stopMinValue = Math.max(1, getInt(p, "stopMinValue", s.stopMinValue));
        s.iceMinValue = Math.max(1, getInt(p, "iceMinValue", s.iceMinValue));
        s.stopSpikeSec = Math.max(0.1, getDouble(p, "stopSpikeSec", s.stopSpikeSec));
        s.iceSpikeSec = Math.max(0.1, getDouble(p, "iceSpikeSec", s.iceSpikeSec));
        s.autoCut = getBool(p, "autoCut", s.autoCut);
        s.extendRight = getBool(p, "extendRight", s.extendRight);
        s.keyBuyIceberg = getKey(p, "keyBuyIceberg", s.keyBuyIceberg);
        s.keySellIceberg = getKey(p, "keySellIceberg", s.keySellIceberg);
        s.keyBuyStop = getKey(p, "keyBuyStop", s.keyBuyStop);
        s.keySellStop = getKey(p, "keySellStop", s.keySellStop);
        s.mboRunMinLevels = Math.max(1, getInt(p, "mboRunMinLevels", s.mboRunMinLevels));
        s.mboRunGapMs = Math.max(1, getInt(p, "mboRunGapMs", s.mboRunGapMs));
        s.mboIceMinReloads = Math.max(1, getInt(p, "mboIceMinReloads", s.mboIceMinReloads));
        s.mboIceReloadMs = Math.max(1, getInt(p, "mboIceReloadMs", s.mboIceReloadMs));
        s.mboIceWindowSec = Math.max(0.1, getDouble(p, "mboIceWindowSec", s.mboIceWindowSec));
        s.atrEnabled = getBool(p, "atrEnabled", s.atrEnabled);
        s.atrMinutes = Math.max(1, Math.min(240, getInt(p, "atrMinutes", s.atrMinutes)));
        s.atrPeriod = Math.max(1, getInt(p, "atrPeriod", s.atrPeriod));
        String m = p.getProperty("atrMultipliers");
        if (m != null && !m.trim().isEmpty()) s.atrMultipliers = m.trim();
        s.showInfoLabel = getBool(p, "showInfoLabel", s.showInfoLabel);
        s.labelFontSize = Math.max(8, Math.min(40, getInt(p, "labelFontSize", s.labelFontSize)));
        s.zoneLineWidth = Math.max(1, Math.min(8, getInt(p, "zoneLineWidth", s.zoneLineWidth)));
        s.atrLineWidth = Math.max(1, Math.min(8, getInt(p, "atrLineWidth", s.atrLineWidth)));
        s.buyLine = getEnum(p, "buyLine", LineKind.class, s.buyLine);
        s.sellLine = getEnum(p, "sellLine", LineKind.class, s.sellLine);
        s.stopZone = getStyle(p, "stopZone", s.stopZone);
        s.icebergZone = getStyle(p, "icebergZone", s.icebergZone);
        s.atrLine = getStyle(p, "atrLine", s.atrLine);
        s.labelText = getStyle(p, "labelText", s.labelText);
        return s;
    }

    private static String getKey(Properties p, String key, String def) {
        String v = p.getProperty(key);
        return v == null || v.trim().isEmpty() ? def : v.trim();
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
