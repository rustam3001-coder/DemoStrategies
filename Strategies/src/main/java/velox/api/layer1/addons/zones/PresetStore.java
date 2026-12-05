package velox.api.layer1.addons.zones;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/** Built-in presets ("NQ Default", "ES Default") plus user presets stored as files next to the settings. */
public final class PresetStore {
    public static final String NQ_DEFAULT = "NQ Default";
    public static final String ES_DEFAULT = "ES Default";
    private static final String EXT = ".properties";

    private PresetStore() { }

    public static boolean isBuiltin(String name) {
        return NQ_DEFAULT.equals(name) || ES_DEFAULT.equals(name);
    }

    public static String sanitize(String name) {
        if (name == null) return "";
        return name.trim().replaceAll("[^A-Za-z0-9._ -]", "_");
    }

    private static Path dir() { return ZoneSettings.configDir().resolve("presets"); }

    private static Path fileFor(String name) { return dir().resolve(sanitize(name) + EXT); }

    /** Built-ins first, then user presets alphabetically. */
    public static List<String> names() {
        List<String> out = new ArrayList<>();
        out.add(NQ_DEFAULT);
        out.add(ES_DEFAULT);
        List<String> user = new ArrayList<>();
        Path d = dir();
        if (Files.isDirectory(d)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(d, "*" + EXT)) {
                for (Path f : ds) {
                    String n = f.getFileName().toString();
                    n = n.substring(0, n.length() - EXT.length());
                    if (!isBuiltin(n)) user.add(n);
                }
            } catch (IOException | RuntimeException ignored) {
                // show built-ins only
            }
        }
        Collections.sort(user, String.CASE_INSENSITIVE_ORDER);
        out.addAll(user);
        return out;
    }

    /** Returns null if the preset does not exist or cannot be read. */
    public static ZoneSettings load(String name) {
        if (NQ_DEFAULT.equals(name)) return ZoneSettings.nqDefault();
        if (ES_DEFAULT.equals(name)) return ZoneSettings.esDefault();
        Path f = fileFor(name);
        if (!Files.isRegularFile(f)) return null;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return ZoneSettings.fromProperties(p, new ZoneSettings());
    }

    /** Returns false for built-in names, empty names and I/O errors. */
    public static boolean save(String name, ZoneSettings s) {
        String clean = sanitize(name);
        if (clean.isEmpty() || isBuiltin(clean)) return false;
        try {
            Files.createDirectories(dir());
            try (OutputStream out = Files.newOutputStream(fileFor(clean))) {
                s.toProperties().store(out, "Zones add-on preset " + clean);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static boolean delete(String name) {
        if (isBuiltin(name)) return false;
        try {
            return Files.deleteIfExists(fileFor(name));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
