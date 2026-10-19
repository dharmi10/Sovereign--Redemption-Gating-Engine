package io.sovereign.sim;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Loads a scenario from YAML, either from the classpath (the three bundled scenarios) or from a
 * file (anything an analyst writes).
 *
 * <p>Unknown properties are rejected. A scenario with a typo in a field name would otherwise run
 * happily with that field at its default, which is exactly the kind of silent wrongness this whole
 * project exists to avoid.
 */
public final class ScenarioLoader {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private ScenarioLoader() {
    }

    /** One of the bundled scenarios: {@code baseline}, {@code adverse} or {@code severe}. */
    public static Scenario bundled(String name) {
        String resource = "/scenarios/" + name + ".yaml";
        try (InputStream in = ScenarioLoader.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("no bundled scenario named " + name);
            }
            return YAML.readValue(in, Scenario.class);
        } catch (IOException e) {
            throw new IllegalStateException("could not read bundled scenario " + name, e);
        }
    }

    public static Scenario fromFile(Path path) {
        try {
            return YAML.readValue(Files.readAllBytes(path), Scenario.class);
        } catch (IOException e) {
            throw new IllegalArgumentException("could not read scenario file " + path, e);
        }
    }

    public static Scenario fromYaml(String yaml) {
        try {
            return YAML.readValue(yaml, Scenario.class);
        } catch (IOException e) {
            throw new IllegalArgumentException("could not parse scenario YAML", e);
        }
    }

    /** The scenarios bundled with Sovereign, in the order they are meant to be read. */
    public static java.util.List<String> bundledNames() {
        return java.util.List.of("baseline", "adverse", "severe");
    }
}
