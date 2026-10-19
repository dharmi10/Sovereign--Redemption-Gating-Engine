package io.sovereign.app.config;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * The build that produced a run, recorded on the run record of §7.
 *
 * <p>Deliberately outside both digests. Two builds of the same engine must produce the same
 * result for the same inputs; if they do not, that is the bug the determinism digest exists to
 * catch, and baking the commit into the hash would hide it.
 */
public final class EngineVersion {

    private static final String VALUE = load();

    private EngineVersion() {
    }

    public static String value() {
        return VALUE;
    }

    private static String load() {
        try (InputStream in = EngineVersion.class.getResourceAsStream("/engine-version.properties")) {
            if (in == null) {
                return "dev";
            }
            Properties properties = new Properties();
            properties.load(in);
            return properties.getProperty("git.commit", "dev");
        } catch (IOException e) {
            return "dev";
        }
    }
}
