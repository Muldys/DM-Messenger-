package dmmessenger.config;

import org.yaml.snakeyaml.DumperOptions.FlowStyle;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Localizes comments in place without serializing administrator-owned YAML values. */
final class ConfigComments {
    private static final String LANGUAGE_EN = "Configuration comment language: ru, en, or auto.";
    private static final String LANGUAGE_RU = "Язык комментариев конфигов: ru, en или auto.";
    private static final Map<String, Set<String>> LEGACY_FORMAT_COMMENTS = Map.of(
            "dmmessenger.format.color", Set.of("&0-&f",
                    "Reserved permission for &0-&f; formatting is currently available to everyone.",
                    "Резерв права на &0-&f; оформление сейчас доступно всем."),
            "dmmessenger.format.hex", Set.of("&#RRGGBB",
                    "Reserved permission for &#RRGGBB; formatting is currently available to everyone.",
                    "Резерв права на &#RRGGBB; оформление сейчас доступно всем."),
            "dmmessenger.format.gradient", Set.of("<gradient:#RRGGBB:#RRGGBB>...</gradient>",
                    "Reserved permission for <gradient:#A:#B>; formatting is currently available to everyone.",
                    "Резерв права на <gradient:#A:#B>; оформление сейчас доступно всем."),
            "dmmessenger.format.style", Set.of("&l, &o, &n, &m, &k, &r",
                    "Reserved permission for &l, &o, &n, &m, &k, &r; formatting is currently available to everyone.",
                    "Резерв права на &l, &o, &n, &m, &k, &r; оформление сейчас доступно всем."));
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
            if (mapping.getFlowStyle() == FlowStyle.FLOW) {
                return source.substring(0, position + 1) + "config_language: " + language + ", " + source.substring(position + 1);
            }
            return source.substring(0, position) + comment + newline + "config_language: " + language
                    + newline + source.substring(position);
        }
        throw new ConfigException("config.yml must contain a YAML mapping");
    }

    static String withChatVoice(String source, boolean moderation, boolean enabled) throws IOException {
        return withChatVoice(source, moderation, enabled, "en");
    }

    private static String withNicknamePrefix(String source) {
        MappingNode root = (MappingNode) yaml().compose(new StringReader(source));
        if (child(root, "custom_nickname_prefix") != null) return source;
        int[] offsets = characterOffsets(source);
        int firstKey = offsets[root.getValue().get(0).getKeyNode().getStartMark().getIndex()];
        String setting = "custom_nickname_prefix: \"\"";
        if (root.getFlowStyle() == FlowStyle.FLOW) {
            int brace = source.lastIndexOf('{', firstKey);
            return source.substring(0, brace + 1) + setting + ", " + source.substring(brace + 1);
        }
        int position = lineStart(source, firstKey);
        String newline = source.contains("\r\n") ? "\r\n" : "\n";
        return source.substring(0, position) + setting + newline + source.substring(position);
    }

    static String withChatVoice(String source, boolean moderation, boolean enabled, String language) throws IOException {
        Set<String> keys = moderation ? Set.of("admin_chat") : Set.of("local_chat", "global_chat");
        Set<String> missing = new java.util.HashSet<>(keys);
        for (Setting setting : settings(source)) {
            if (setting.path.size() == 2 && setting.path.get(0).equals("voice"))
                missing.remove(setting.path.get(setting.path.size() - 1));
        }
        if (!missing.isEmpty()) source = addMissingDefaults(source, template("messenger.yml", language), "voice", missing);
        Node root = yaml().compose(new StringReader(source));
        Map<Node, Integer> references = new IdentityHashMap<>();
        countReferences(root, references);
        List<Setting> all = settings(source);
        // Editing shared voice nodes could also change unrelated settings through aliases.
        Node voice = child(root, "voice");
        if (references.getOrDefault(voice, 0) > 1) throw new ConfigException("Voice commands cannot edit a shared voice mapping");
        for (String key : keys) if (references.getOrDefault(child(voice, key), 0) > 1)
            throw new ConfigException("Voice commands cannot edit a shared voice boolean");
        int[] offsets = characterOffsets(source);
        List<Replacement> edits = new ArrayList<>();
        for (Setting setting : all) {
            if (setting.path.size() != 2 || !setting.path.get(0).equals("voice")
                    || !keys.contains(setting.path.get(setting.path.size() - 1))) continue;
            Node value = setting.value;
            int start = offsets[value.getStartMark().getIndex()], end = offsets[value.getEndMark().getIndex()];
            if (!(value instanceof ScalarNode) || !source.substring(start, end).matches("(?i:true|false|yes|no|on|off)"))
                throw new ConfigException("Voice commands require plain boolean settings");
            edits.add(new Replacement(start, end, Boolean.toString(enabled)));
        }
        if (edits.size() != keys.size()) throw new ConfigException("Cannot locate voice chat settings");
        edits.sort(java.util.Comparator.comparingInt(Replacement::start).reversed());
        StringBuilder result = new StringBuilder(source);
        for (Replacement edit : edits) result.replace(edit.start, edit.end, edit.text);
        return result.toString();
    }

    private static void countReferences(Node node, Map<Node, Integer> references) {
        if (node == null || references.merge(node, 1, Integer::sum) > 1) return;
        if (node instanceof MappingNode mapping) for (var entry : mapping.getValue()) {
            countReferences(entry.getKeyNode(), references);
            countReferences(entry.getValueNode(), references);
        }
        else if (node instanceof SequenceNode sequence) for (Node child : sequence.getValue()) countReferences(child, references);
    }

    private static Node child(Node node, String name) {
        if (node instanceof MappingNode mapping) for (var entry : mapping.getValue()) {
            if (entry.getKeyNode() instanceof ScalarNode key && key.getValue().equals(name)) return entry.getValueNode();
        }
        return null;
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
        return LEGACY_FORMAT_COMMENTS.getOrDefault(path.get(1), Set.of()).contains(comment);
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
                        mapping.getFlowStyle() == FlowStyle.FLOW));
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

    private static String addMissingDefaults(String source, String template, String section, Set<String> missing) {
        Setting target = settings(source).stream().filter(setting -> setting.path.equals(List.of(section)))
                .findFirst().orElseThrow();
        MappingNode mapping = (MappingNode) target.value;
        // An alias refers to a separate mapping that may be shared by other sections.
        if (mapping.getStartMark().getIndex() < target.key.getStartMark().getIndex()) return source;

        boolean flow = mapping.getFlowStyle() == FlowStyle.FLOW;
        int[] templateOffsets = characterOffsets(template);
        List<String> entries = new ArrayList<>();
        for (Setting setting : settings(template)) {
            if (setting.path.size() != 2 || !section.equals(setting.path.get(0))
                    || !missing.contains(setting.path.get(setting.path.size() - 1))) continue;
            int start = templateOffsets[setting.key.getStartMark().getIndex()];
            int valueEnd = templateOffsets[setting.value.getEndMark().getIndex()];
            int lineEnd = template.indexOf('\n', valueEnd);
            if (lineEnd < 0) lineEnd = template.length();
            entries.add(template.substring(start, flow ? valueEnd : lineEnd).stripTrailing());
        }

        return insertDefaults(source, mapping, entries, false);
    }

    private static String insertDefaults(String source, MappingNode mapping, List<String> entries, boolean multilineFlow) {
        int[] offsets = characterOffsets(source);
        int start = offsets[mapping.getStartMark().getIndex()];
        String newline = source.contains("\r\n") ? "\r\n" : "\n";
        if (mapping.getFlowStyle() == FlowStyle.FLOW) {
            int position = source.indexOf('{', start) + 1;
            String separator = mapping.getValue().isEmpty() ? "" : ", ";
            if (!multilineFlow) {
                return source.substring(0, position) + String.join(", ", entries) + separator + source.substring(position);
            }
            String indent = " ".repeat(mapping.getStartMark().getColumn() + 2);
            return source.substring(0, position) + newline + indent + String.join(newline + indent, entries)
                    + newline + indent + source.substring(position);
        }

        int end = offsets[mapping.getEndMark().getIndex()];
        int endLine = lineStart(source, end);
        int position = source.substring(endLine, end).isBlank() ? endLine : end;
        int indentLine = lineStart(source, start);
        if (source.charAt(start) == '&' || source.charAt(start) == '!') {
            int firstKey = offsets[mapping.getValue().get(0).getKeyNode().getStartMark().getIndex()];
            indentLine = lineStart(source, firstKey);
        }
        int indentEnd = indentLine;
        while (source.charAt(indentEnd) == ' ') indentEnd++;
        String indent = source.substring(indentLine, indentEnd);
        String prefix = position == endLine ? "" : newline;
        return source.substring(0, position) + prefix + indent + String.join(newline + indent, entries)
                + newline + source.substring(position);
    }

    private static String addSecurityDefaults(String source, String template, Map<String, Object> values) {
        Map<List<String>, List<Setting>> defaults = new LinkedHashMap<>();
        for (Setting setting : settings(template)) {
            List<String> path = setting.path;
            if (path.get(0).equals("transport") || path.get(0).equals("repeat_text") || path.get(0).equals("native_chat") || (path.get(0).equals("rate_limits")
                    && (path.size() == 1 || SecurityOptions.TRANSPORT_ACTIONS.contains(path.get(1))))) {
                defaults.computeIfAbsent(path.subList(0, path.size() - 1), key -> new ArrayList<>()).add(setting);
            }
        }
        int[] templateOffsets = characterOffsets(template);
        for (var entry : defaults.entrySet()) {
            Map<?, ?> existing = values;
            for (String key : entry.getKey()) {
                existing = existing.get(key) instanceof Map<?, ?> child ? child : null;
                if (existing == null) break;
            }
            if (existing == null) continue;
            List<Setting> missing = new ArrayList<>();
            for (Setting setting : entry.getValue()) {
                if (!existing.containsKey(setting.path.get(setting.path.size() - 1))) missing.add(setting);
            }
            if (missing.isEmpty()) continue;

            MappingNode target;
            if (entry.getKey().isEmpty()) {
                target = (MappingNode) yaml().compose(new StringReader(source));
            } else {
                List<String> path = entry.getKey();
                List<Setting> sourceSettings = settings(source);
                Setting section = sourceSettings.stream().filter(setting -> setting.path.equals(path))
                        .findFirst().orElse(null);
                // Inherited or anchored mappings may also be used by other settings.
                if (section == null || !(section.value instanceof MappingNode mapping)
                        || sourceSettings.stream().anyMatch(setting -> setting.value.getAnchor() != null
                                && setting.path.size() <= path.size()
                                && setting.path.equals(path.subList(0, setting.path.size())))) {
                    continue;
                }
                target = mapping;
            }
            boolean flow = target.getFlowStyle() == FlowStyle.FLOW;
            List<String> lines = new ArrayList<>();
            for (Setting setting : missing) {
                securityDefaultLines(template, templateOffsets, defaults, setting, "", flow, lines);
            }
            source = insertDefaults(source, target, lines, true);
        }
        return source;
    }

    private static void securityDefaultLines(String template, int[] offsets, Map<List<String>, List<Setting>> defaults,
            Setting setting, String indent, boolean flow, List<String> lines) {
        int start = offsets[setting.key.getStartMark().getIndex()];
        int end = template.indexOf('\n', start);
        String line = template.substring(start, end < 0 ? template.length() : end).stripTrailing();
        List<Setting> children = defaults.getOrDefault(setting.path, List.of());
        if (flow) {
            int comment = line.indexOf('#');
            String syntax = children.isEmpty() ? "," : " {";
            line = line.substring(0, comment).stripTrailing() + syntax + "  " + line.substring(comment);
        }
        lines.add(indent + line);
        for (Setting child : children) securityDefaultLines(template, offsets, defaults, child, indent + "  ", flow, lines);
        if (flow && !children.isEmpty()) lines.add(indent + "},");
    }

    static void update(Path directory, List<String> files, String language, Map<String, Set<String>> missingDefaults,
            Map<String, Object> security)
            throws IOException {
        Map<Path, String> changes = new LinkedHashMap<>();
        for (String file : files) {
            Path target = directory.resolve(file);
            String before = Files.readString(target, StandardCharsets.UTF_8);
            String prepared = file.equals("config.yml") ? withLanguage(before, language) : before;
            if (file.equals("config.yml")) {
                prepared = withNicknamePrefix(prepared);
                Set<String> databaseDefaults = new java.util.HashSet<>(Set.of("type", "mysql_host", "mysql_port",
                        "mysql_database", "mysql_username", "mysql_password", "mysql_ssl_mode", "pool_size",
                        "worker_threads", "connection_timeout_ms"));
                for (Setting setting : settings(prepared))
                    if (setting.path.size() == 2 && setting.path.get(0).equals("database"))
                        databaseDefaults.remove(setting.path.get(setting.path.size() - 1));
                if (!databaseDefaults.isEmpty()) prepared = addMissingDefaults(prepared,
                        template(file, language), "database", databaseDefaults);
            }
            Set<String> missing = missingDefaults.getOrDefault(file, Set.of());
            if (!missing.isEmpty()) {
                String section = file.equals("permissions.yml") ? "defaults" : "messages";
                prepared = addMissingDefaults(prepared, template(file, language), section, missing);
            }
            if (file.equals("security.yml")) prepared = addSecurityDefaults(prepared, template(file, language), security);
            if (file.equals("channels.yml")) {
                for (String channel : List.of("local", "global", "admin", "admin_system")) {
                    String current = prepared;
                    if (settings(current).stream().noneMatch(setting -> setting.path.equals(List.of(channel, "worlds"))))
                        prepared = addMissingDefaults(prepared, template(file, language), channel, Set.of("worlds"));
                }
            }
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
