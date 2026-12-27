package dmmessenger.config;

import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Separate loading lets an invalid live transport configuration leave the messenger running. */
public final class LiveVoiceConfigLoader {
    public static final String FILE = "live-voice.yml";
    private static final long MAX_BYTES = 1_048_576;
    private static final Set<String> KEYS = Set.of("enabled", "bind_host", "port", "public_host", "public_port",
            "max_distance", "mtu", "max_packets_per_second", "session_timeout_seconds",
            "simple_enabled", "simple_port", "simple_public_port");

    private LiveVoiceConfigLoader() { }

    public static LiveVoiceOptions load(Path directory) {
        return loadAll(directory).live();
    }

    public static SimpleVoiceOptions loadSimple(Path directory) {
        return loadAll(directory).simple();
    }

    private record Loaded(LiveVoiceOptions live, SimpleVoiceOptions simple) { }

    private static Loaded loadAll(Path directory) {
        Path root = directory.toAbsolutePath().normalize();
        Path file = root.resolve(FILE);
        try {
            Files.createDirectories(root);
            if (!Files.exists(file)) {
                String language = language(root);
                String template = ConfigComments.template(FILE, language);
                // CREATE_NEW preserves a file created concurrently by an administrator or another loader.
                try { Files.writeString(file, template, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW); }
                catch (FileAlreadyExistsException alreadyCreated) { /* Read the existing settings below. */ }
            }
            String source = source(file);
            // Construction validates duplicates, nesting and alias limits before examining scalar syntax.
            ConfigComments.yaml().load(source);
            Node document = ConfigComments.yaml().compose(new StringReader(source));
            if (!(document instanceof MappingNode mapping)) throw invalid("must contain a YAML mapping");
            Map<String, ScalarNode> values = new HashMap<>();
            for (var entry : mapping.getValue()) {
                if (!(entry.getKeyNode() instanceof ScalarNode key) || !key.getTag().equals(Tag.STR)
                        || !KEYS.contains(key.getValue())) throw invalid("contains an unknown setting");
                if (!(entry.getValueNode() instanceof ScalarNode value))
                    throw invalid(key.getValue() + " must be a scalar");
                values.put(key.getValue(), value);
            }
            LiveVoiceOptions defaults = LiveVoiceOptions.DEFAULTS;
            var live = new LiveVoiceOptions(bool(values, "enabled", defaults.enabled()),
                    text(values, "bind_host", defaults.bindHost()), number(values, "port", defaults.port()),
                    text(values, "public_host", defaults.publicHost()), number(values, "public_port", defaults.publicPort()),
                    number(values, "max_distance", defaults.maxDistance()), number(values, "mtu", defaults.mtu()),
                    number(values, "max_packets_per_second", defaults.maxPacketsPerSecond()),
                    number(values, "session_timeout_seconds", defaults.sessionTimeoutSeconds()));
            boolean simpleEnabled = bool(values, "simple_enabled", true);
            int simplePort = number(values, "simple_port", SimpleVoiceOptions.DEFAULT_PORT);
            int simplePublicPort = number(values, "simple_public_port", 0);
            if (simplePort < 1 || simplePort > 65535) throw invalid("simple_port must be 1..65535");
            if (simplePublicPort < 0 || simplePublicPort > 65535)
                throw invalid("simple_public_port must be 0..65535");
            var simpleTransport = new LiveVoiceOptions(live.enabled() && simpleEnabled, live.bindHost(),
                    simplePort, live.publicHost(), simplePublicPort, live.maxDistance(), live.mtu(),
                    live.maxPacketsPerSecond(), live.sessionTimeoutSeconds());
            if (simpleTransport.enabled() && simplePort == live.port())
                throw invalid("simple_port and port must differ when both transports are enabled");
            return new Loaded(live, new SimpleVoiceOptions(simpleTransport.enabled(), simpleTransport));
        } catch (ConfigException error) { throw error; }
        catch (IOException | RuntimeException error) { throw new ConfigException("Cannot load " + FILE, error); }
    }

    private static String language(Path root) throws IOException {
        Path primary = root.resolve("config.yml");
        Object choice = System.getProperty("dmmessenger.configLanguage", "auto");
        if (Files.exists(primary)) {
            Object existing = ConfigComments.yaml().load(source(primary));
            if (!(existing instanceof Map<?, ?> settings)) throw invalid("config.yml must contain a YAML mapping");
            if (settings.containsKey("config_language")) choice = settings.get("config_language");
        }
        return ConfigComments.resolve(choice, Locale.getDefault());
    }

    private static String source(Path file) throws IOException {
        if (Files.size(file) > MAX_BYTES) throw invalid(file.getFileName() + " exceeds 1 MiB");
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static boolean bool(Map<String, ScalarNode> values, String key, boolean fallback) {
        ScalarNode value = values.get(key);
        if (value == null) return fallback;
        if (!value.getTag().equals(Tag.BOOL) || !(value.getValue().equals("true") || value.getValue().equals("false")))
            throw invalid(key + " must be true or false");
        return value.getValue().equals("true");
    }

    private static String text(Map<String, ScalarNode> values, String key, String fallback) {
        ScalarNode value = values.get(key);
        if (value == null) return fallback;
        if (!value.getTag().equals(Tag.STR)) throw invalid(key + " must be a string");
        return value.getValue();
    }

    private static int number(Map<String, ScalarNode> values, String key, int fallback) {
        ScalarNode value = values.get(key);
        if (value == null) return fallback;
        if (!value.getTag().equals(Tag.INT) || !value.getValue().matches("0|[1-9][0-9]*"))
            throw invalid(key + " must be a decimal integer");
        try { return Integer.parseInt(value.getValue()); }
        catch (NumberFormatException error) { throw invalid(key + " is too large"); }
    }

    private static ConfigException invalid(String reason) { return new ConfigException(FILE + ": " + reason); }
}
