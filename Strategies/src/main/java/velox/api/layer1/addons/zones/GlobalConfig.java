package velox.api.layer1.addons.zones;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Add-on wide switches (not per instrument). File: ~/Bookmap/Config/zones-addon/global.properties
 * It is created with the defaults on first start so it can be found and edited with any text editor.
 */
final class GlobalConfig {
    private GlobalConfig() { }

    /**
     * Whether the add-on tries to connect to Bookmap's "Stops&Icebergs On-Chart" through the Broadcasting API.
     * Default false: that connection is refused for accounts without access and Bookmap then shows a pop-up each time.
     */
    static boolean useSit() {
        Path f = ZoneSettings.configDir().resolve("global.properties");
        Properties p = new Properties();
        if (Files.isRegularFile(f)) {
            try (InputStream in = Files.newInputStream(f)) {
                p.load(in);
            } catch (IOException | RuntimeException e) {
                return false;
            }
            return Boolean.parseBoolean(p.getProperty("useSit", "false").trim());
        }
        try {
            Files.createDirectories(f.getParent());
            p.setProperty("useSit", "false");
            try (OutputStream out = Files.newOutputStream(f)) {
                p.store(out, "Zones add-on: useSit=true connects to Stops&Icebergs On-Chart (needs access from Bookmap)");
            }
        } catch (IOException | RuntimeException ignored) {
            // best effort
        }
        return false;
    }
}
