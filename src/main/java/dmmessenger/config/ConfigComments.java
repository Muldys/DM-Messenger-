package dmmessenger.config;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Localizes comments in place without serializing administrator-owned YAML values. */
final class ConfigComments {
    private static final String LANGUAGE_EN = "Configuration comment language: ru, en, or auto.";
    private static final String LANGUAGE_RU = "Язык комментариев конфигов: ru, en или auto.";
    record Span(int start, int end) { }
    private record Setting(List<String> path, Node key, Node value, boolean flowParent) { }
    private record Replacement(int start, int end, String text) { }
    private ConfigComments() { }

    static String resolve(Object choice, Locale locale) {
        if (!(choice instanceof String text)) throw new ConfigException("config_language must be ru, en, or auto");
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "ru" -> "ru";
            case "en" -> "en";
            case "auto" -> "ru".equalsIgnoreCase(locale.getLanguage()) ? "ru" : "en";
            default -> throw new ConfigException("config_language must be ru, en, or auto");
        };
    }

    static String template(String file, String language) throws IOException {
        String path = "/defaults/" + ("ru".equals(language) ? "ru/" : "") + file;
        try (InputStream input = ConfigComments.class.getResourceAsStream(path)) {
            if (input == null) throw new IOException("Missing configuration template: " + path);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static Yaml yaml() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(30);
        options.setNestingDepthLimit(30);
        options.setCodePointLimit(1_048_576);
        return new Yaml(new SafeConstructor(options));
    }

    static String withLanguage(String source, String language) {
        Node root = yaml().compose(new StringReader(source));
        int[] offsets = characterOffsets(source);
        if (root instanceof MappingNode mapping) {
            for (var entry : mapping.getValue()) {
                if (entry.getKeyNode() instanceof ScalarNode key && "config_language".equals(key.getValue())) {
                    Node value = entry.getValueNode();
                    return source.substring(0, offsets[value.getStartMark().getIndex()]) + language
                            + source.substring(offsets[value.getEndMark().getIndex()]);
                }
            }
        }
        String newline = source.contains("\r\n") ? "\r\n" : "\n";
        String comment = "# " + ("ru".equals(language) ? LANGUAGE_RU : LANGUAGE_EN);
        if (root instanceof MappingNode mapping) {
            int position = offsets[mapping.getStartMark().getIndex()];
            if (mapping.getFlowStyle() == org.yaml.snakeyaml.DumperOptions.FlowStyle.FLOW) {
                return source.substring(0, position + 1) + "config_language: " + language + ", " + source.substring(position + 1);
            }
            return source.substring(0, position) + comment + newline + "config_language: " + language
                    + newline + source.substring(position);
        }
        throw new ConfigException("config.yml must contain a YAML mapping");
    }

    static String translate(String source, String file, String language) throws IOException {
        String english = template(file, "en"), russian = template(file, "ru");
        List<Span> en = comments(english), ru = comments(russian);
        if (en.size() != ru.size()) throw new IOException("Unpaired template comments: " + file);
        Map<String, String> translations = new HashMap<>();
        translations.put(LANGUAGE_EN, " " + ("ru".equals(language) ? LANGUAGE_RU : LANGUAGE_EN));
        translations.put(LANGUAGE_RU, " " + ("ru".equals(language) ? LANGUAGE_RU : LANGUAGE_EN));
        for (int i = 0; i < en.size(); i++) {
            String enText = english.substring(en.get(i).start + 1, en.get(i).end);
            String ruText = russian.substring(ru.get(i).start + 1, ru.get(i).end);
            String target = "ru".equals(language) ? ruText : enText;
            translations.putIfAbsent(enText.strip(), target);
            translations.putIfAbsent(ruText.strip(), target);
        }
        List<Span> spans = comments(source);
        StringBuilder result = new StringBuilder(source);
        for (int i = spans.size() - 1; i >= 0; i--) {
            Span span = spans.get(i);
            String translated = translations.get(source.substring(span.start + 1, span.end).strip());
            if (translated != null) result.replace(span.start + 1, span.end, translated);
        }
        return addInlineDocumentation(result.toString(), "ru".equals(language) ? russian : english, file, translations.keySet());
    }

    private static String addInlineDocumentation(String source, String template, String file, Set<String> knownComments) {
        Map<Integer, Span> templateComments = commentsByLine(template);
        Map<List<String>, String> documentation = new HashMap<>();
        int[] templateOffsets = characterOffsets(template);
        for (Setting setting : settings(template)) {
            int position = templateOffsets[setting.key.getStartMark().getIndex()];
            Span comment = templateComments.get(lineStart(template, position));
            if (comment != null) documentation.put(setting.path, template.substring(comment.start + 1, comment.end).strip());
        }
        int[] offsets = characterOffsets(source);
        Map<Integer, Span> existingComments = commentsByLine(source);
        List<Replacement> replacements = new ArrayList<>();
        for (Setting setting : settings(source)) {
            String text = documentation.get(setting.path);
            if (text == null || setting.flowParent) continue;
            // Do not insert text into a multiline quoted/plain scalar or flow collection.
            int keyLine = setting.key.getStartMark().getLine();
            if (setting.value.getStartMark().getLine() == keyLine
                    && setting.value.getEndMark().getLine() > keyLine) continue;
            int position = offsets[setting.key.getStartMark().getIndex()];
            Span existing = existingComments.get(lineStart(source, position));
            if (existing != null) {
                String comment = source.substring(existing.start + 1, existing.end).strip();
                if (knownComments.contains(comment) || legacyFormatComment(file, setting.path, comment))
                    replacements.add(new Replacement(existing.start + 1, existing.end, " " + text));
                continue; // Preserve administrator-written inline comments.
            }
            int end = source.indexOf('\n', position);
            if (end < 0) end = source.length();
            if (end > 0 && source.charAt(end - 1) == '\r') end--;
            replacements.add(new Replacement(end, end, "  # " + text));
        }
        replacements.sort(java.util.Comparator.comparingInt(Replacement::start).reversed());
        StringBuilder result = new StringBuilder(source);
        for (Replacement replacement : replacements) result.replace(replacement.start, replacement.end, replacement.text);
        return result.toString();
    }

    private static boolean legacyFormatComment(String file, List<String> path, String comment) {
        if (!"permissions.yml".equals(file) || path.size() != 2 || !"defaults".equals(path.get(0))) return false;
        String old = switch (path.get(1)) {
            case "dmmessenger.format.color" -> "&0-&f";
            case "dmmessenger.format.hex" -> "&#RRGGBB";
            case "dmmessenger.format.gradient" -> "<gradient:#RRGGBB:#RRGGBB>...</gradient>";
            case "dmmessenger.format.style" -> "&l, &o, &n, &m, &k, &r";
            default -> null;
        };
        return comment.equals(old);
    }

    private static int lineStart(String source, int position) { return source.lastIndexOf('\n', position) + 1; }
    private static Map<Integer, Span> commentsByLine(String source) {
        Map<Integer, Span> result = new HashMap<>();
        for (Span comment : comments(source)) result.put(lineStart(source, comment.start), comment);
        return result;
    }
    private static List<Setting> settings(String source) {
        List<Setting> result = new ArrayList<>();
        collectSettings(yaml().compose(new StringReader(source)), List.of(), result,
                Collections.newSetFromMap(new IdentityHashMap<>()));
        return result;
    }
    private static void collectSettings(Node node, List<String> path, List<Setting> result, Set<Node> seen) {
        if (node == null || !seen.add(node)) return;
        if (node instanceof MappingNode mapping) {
            for (var entry : mapping.getValue()) {
                if (!(entry.getKeyNode() instanceof ScalarNode key)) continue;
                List<String> child = new ArrayList<>(path);
                child.add(key.getValue());
                result.add(new Setting(List.copyOf(child), key, entry.getValueNode(),
                        mapping.getFlowStyle() == org.yaml.snakeyaml.DumperOptions.FlowStyle.FLOW));
                collectSettings(entry.getValueNode(), child, result, seen);
            }
        }
    }

    /** Scalar ranges protect hashes inside quotes, block scalars and multiline strings. */
    private static List<Span> comments(String source) {
        int[] offsets = characterOffsets(source);
        boolean[] protectedCharacters = new boolean[source.length()];
        Node root = yaml().compose(new StringReader(source));
        protect(root, offsets, protectedCharacters, Collections.newSetFromMap(new IdentityHashMap<>()));
        List<Span> spans = new ArrayList<>();
        for (int start = 0; start < source.length();) {
            int end = source.indexOf('\n', start);
            if (end < 0) end = source.length();
            int commentEnd = end > start && source.charAt(end - 1) == '\r' ? end - 1 : end;
            for (int i = start; i < commentEnd; i++) {
                if (source.charAt(i) == '#' && !protectedCharacters[i]) {
                    spans.add(new Span(i, commentEnd));
                    break;
                }
            }
            start = end + 1;
        }
        return spans;
    }

    private static void protect(Node node, int[] offsets, boolean[] mask, Set<Node> seen) {
        if (node == null || !seen.add(node)) return;
        if (node instanceof ScalarNode) {
            java.util.Arrays.fill(mask, offsets[node.getStartMark().getIndex()], offsets[node.getEndMark().getIndex()], true);
        } else if (node instanceof MappingNode mapping) {
            for (var entry : mapping.getValue()) {
                protect(entry.getKeyNode(), offsets, mask, seen);
                protect(entry.getValueNode(), offsets, mask, seen);
            }
        } else if (node instanceof SequenceNode sequence) {
            for (Node entry : sequence.getValue()) protect(entry, offsets, mask, seen);
        }
    }

    private static int[] characterOffsets(String source) {
        int[] offsets = new int[source.codePointCount(0, source.length()) + 1];
        int position = 0;
        for (int i = 0; i < offsets.length - 1; i++) {
            offsets[i] = position;
            position += Character.charCount(source.codePointAt(position));
        }
        offsets[offsets.length - 1] = position;
        return offsets;
    }

    static void update(Path directory, List<String> files, String language) throws IOException {
        Map<Path, String> changes = new java.util.LinkedHashMap<>();
        for (String file : files) {
            Path target = directory.resolve(file);
            String before = Files.readString(target, StandardCharsets.UTF_8);
            String prepared = file.equals("config.yml") ? withLanguage(before, language) : before;
            String after = translate(prepared, file, language);
            if (!before.equals(after)) changes.put(target, after);
        }
        // Prepare all translations before touching any existing file.
        for (var entry : changes.entrySet()) write(entry.getKey(), entry.getValue());
    }

    static void write(Path target, String content) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), ".dm-comments-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(temporary); }
    }
}
