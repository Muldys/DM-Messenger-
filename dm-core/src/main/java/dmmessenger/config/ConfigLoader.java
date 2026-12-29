package dmmessenger.config;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class ConfigLoader {
    private static final List<String> FILES = List.of(
            "config.yml", "channels.yml", "tabs.yml", "messages.yml", "reports.yml", "permissions.yml", "messenger.yml", "security.yml");
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Set<String> ROUTES = Set.of("local_xz", "global", "authorized_broadcast", "direct", "system");
    private static final Set<String> PLACEHOLDERS = Set.of("player", "uuid", "prefix", "suffix", "message",
            "world", "channel", "time", "receiver");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z_]+)}");
    private static final Set<String> REQUIRED_CHANNELS = Set.of("local", "global", "private", "system", "admin", "admin_system");
    private static final Set<String> RESERVED_PRIVATE = Set.of("spy_local", "spy_private");
    private static final Set<String> FORMATTING_PERMISSIONS = Set.of(
            "dmmessenger.format.color", "dmmessenger.format.hex", "dmmessenger.format.gradient", "dmmessenger.format.style",
            "dmmessenger.customnickname.color", "dmmessenger.customnickname.gradient", "dmmessenger.customnickname.style",
            "dmmessenger.groups.color", "dmmessenger.groups.gradient", "dmmessenger.groups.style");
    private static final Set<String> PLAYER_PERMISSIONS = Set.of("dmmessenger.general", "dmmessenger.local.send",
            "dmmessenger.global.send", "dmmessenger.private.send", "dmmessenger.private.toggle", "dmmessenger.ignore.use",
            "dmmessenger.report.create", "dmmessenger.report.view.own", "dmmessenger.groups.use",
            "dmmessenger.voice.send", "dmmessenger.voice.receive");
    private static final Set<String> VOICE_CONTROL_PERMISSIONS = Set.of(
            "dmmessenger.voicemessages.general.toggle", "dmmessenger.voicemessages.admin.toggle");
    private static final Map<Integer, String> BUTTONS = Map.of(
            45, "previous", 46, "decoration", 47, "open", 48, "in_progress", 49, "refresh",
            50, "resolved", 51, "sort", 52, "decoration", 53, "next");

    private final Path directory;
    private final String bootLanguage;
    private final java.util.Locale locale;

    public ConfigLoader(Path directory) {
        this(directory, System.getProperty("dmmessenger.configLanguage", "auto"), java.util.Locale.getDefault());
    }
    ConfigLoader(Path directory, String bootLanguage, java.util.Locale locale) {
        this.directory = directory.toAbsolutePath().normalize();
        this.bootLanguage = bootLanguage;
        this.locale = locale;
    }

    public ConfigSnapshot load() {
        return load(null);
    }
    public ConfigSnapshot changeCommentLanguage(String language) {
        return load(language);
    }
    private ConfigSnapshot load(String requestedLanguage) {
        return loaderContext(() -> loadSnapshot(requestedLanguage));
    }

    private ConfigSnapshot loadSnapshot(String requestedLanguage) {
        try {
            Files.createDirectories(directory);
            Map<String, Object> existing = Files.exists(directory.resolve("config.yml")) ? read("config.yml") : Map.of();
            String language = ConfigComments.resolve(requestedLanguage != null ? requestedLanguage
                    : existing.getOrDefault("config_language", bootLanguage), locale);
            for (String file : FILES) {
                Path target = directory.resolve(file);
                if (!Files.exists(target)) {
                    String template = ConfigComments.template(file, language);
                    if (file.equals("config.yml")) template = ConfigComments.withLanguage(template, language);
                    ConfigComments.write(target, template);
                }
            }
            Map<String, Object> settings = read("config.yml");
            Object nicknamePrefix = settings.getOrDefault("custom_nickname_prefix", "");
            if (!(nicknamePrefix instanceof String customNicknamePrefix)
                    || customNicknamePrefix.length() > 32
                    || customNicknamePrefix.codePoints().anyMatch(Character::isISOControl))
                throw new ConfigException("custom_nickname_prefix must be a string of up to 32 characters without controls");
            ZoneId.of(string(settings, "timezone"));
            Map<String, Object> database = map(settings.get("database"), "database");
            String dbFile = string(database, "file");
            Path relative = Path.of(dbFile);
            if (relative.isAbsolute() || !directory.resolve(relative).normalize().startsWith(directory)
                    || dbFile.isBlank() || relative.getNameCount() == 0) {
                throw new ConfigException("database.file должен находиться внутри config/dmmessenger");
            }
            DatabaseOptions db = databaseOptions(database, dbFile);

            int maxGroupsPerPlayer = 5;
            int maxGroupNameLength = 16;
            String groupChatFormat = "&7[&b{channel}&7] {prefix}{player}{suffix}&7 » &f{message}";
            if (settings.get("groups") != null) {
                Map<String, Object> grp = map(settings.get("groups"), "groups");
                if (grp.containsKey("max_per_player")) {
                    maxGroupsPerPlayer = integer(grp, "max_per_player", 1, 20);
                }
                if (grp.containsKey("max_name_length")) {
                    maxGroupNameLength = integer(grp, "max_name_length", 4, 32);
                }
                if (grp.containsKey("format")) {
                    groupChatFormat = string(grp, "format");
                    var gm = PLACEHOLDER.matcher(groupChatFormat);
                    while (gm.find()) if (!PLACEHOLDERS.contains(gm.group(1)))
                        throw new ConfigException("Неизвестный placeholder в groups.format: " + gm.group());
                }
            }

            Map<String, Object> rawChannels = read("channels.yml");
            Map<String, ChannelDefinition> channels = new LinkedHashMap<>();
            for (Map.Entry<String, Object> item : rawChannels.entrySet()) {
                if (item.getKey().equals("schema_version")) continue;
                String id = requireId(item.getKey());
                Map<String, Object> c = map(item.getValue(), "channel " + id);
                String routing = string(c, "routing");
                if (!ROUTES.contains(routing)) throw new ConfigException("Неизвестная маршрутизация: " + routing);
                String builtInRoute = switch (id) {
                    case "local" -> "local_xz";
                    case "global" -> "global";
                    case "admin" -> "authorized_broadcast";
                    case "private" -> "direct";
                    case "system", "admin_system" -> "system";
                    default -> null;
                };
                if (builtInRoute != null && !builtInRoute.equals(routing))
                    throw new ConfigException("Нельзя менять тип базового канала: " + id);
                if (builtInRoute == null && !Set.of("local_xz", "global", "authorized_broadcast").contains(routing))
                    throw new ConfigException("Пользовательский канал требует local_xz/global/authorized_broadcast: " + id);
                String exposure = string(c, "exposure");
                if (!Set.of("vanilla_allowed", "modded_only").contains(exposure))
                    throw new ConfigException("Некорректная exposure: " + id);
                if (RESERVED_PRIVATE.contains(id) && !exposure.equals("modded_only"))
                    throw new ConfigException("Закрытый канал требует клиентский DM Messenger: " + id);
                String format = string(c, "format");
                var matcher = PLACEHOLDER.matcher(format);
                while (matcher.find()) if (!PLACEHOLDERS.contains(matcher.group(1)))
                    throw new ConfigException("Неизвестный placeholder: " + matcher.group());
                double radius = 0;
                if (routing.equals("local_xz")) {
                    Object value = c.get("radius");
                    if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0 || n.doubleValue() > 30_000_000)
                        throw new ConfigException("Радиус должен быть конечным неотрицательным числом: " + id);
                    radius = ((Number) value).doubleValue();
                    bool(c, "notify_no_receivers");
                }
                String symbol = routing.equals("global") ? string(c, "symbol_ch") : "!";
                if (symbol.isBlank() || symbol.length() > 8) throw new ConfigException("Некорректный symbol_ch");
                boolean all = routing.equals("global") && onOff(c.get("all_chat"));
                List<String> worldList = c.containsKey("worlds") ? strings(c.get("worlds"), "worlds") : List.of();
                if (worldList.size() > 64 || new HashSet<>(worldList).size() != worldList.size()
                        || worldList.stream().anyMatch(world -> !world.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || world.length() > 128))
                    throw new ConfigException("worlds требует до 64 уникальных ID миров namespace:path: " + id);
                channels.put(id, new ChannelDefinition(id, bool(c, "enabled"), routing,
                        permission(c, "read_permission"), permission(c, "send_permission"), exposure,
                        format, radius, symbol, all, !c.containsKey("notify_no_receivers") || bool(c, "notify_no_receivers"),
                        Set.copyOf(worldList)));
            }
            if (channels.size() > 64 || !channels.keySet().containsAll(REQUIRED_CHANNELS))
                throw new ConfigException("Требуются базовые каналы; всего не более 64");
            Set<String> channelSymbols = new HashSet<>();
            for (ChannelDefinition channel : channels.values()) {
                if (channel.enabled() && "global".equals(channel.routing()) && !channelSymbols.add(channel.globalSymbol()))
                    throw new ConfigException("Повтор префикса включённых каналов: " + channel.globalSymbol());
            }
            List<TabDefinition> tabs = new ArrayList<>();
            Map<String, Object> rawTabs = map(read("tabs.yml").get("tabs"), "tabs");
            for (var item : rawTabs.entrySet()) {
                String id = requireId(item.getKey());
                Map<String, Object> t = map(item.getValue(), "tab " + id);
                List<String> ids = strings(t.get("channels"), "channels");
                String defaultChannel = string(t, "default_channel");
                if (ids.isEmpty() || !ids.contains(defaultChannel) || !channels.keySet().containsAll(ids))
                    throw new ConfigException("Некорректные ссылки вкладки: " + id);
                if (new HashSet<>(ids).size() != ids.size()) throw new ConfigException("Повтор канала во вкладке: " + id);
                tabs.add(new TabDefinition(id, string(t, "display_name"), permission(t, "permission"),
                        defaultChannel, bool(t, "unread_counter"), ids));
            }
            if (tabs.isEmpty() || tabs.size() > 64 || !rawTabs.keySet().containsAll(Set.of("general", "admin")))
                throw new ConfigException("Требуются вкладки general/admin; всего не более 64");
            Map<String, String> messages = new HashMap<>();
            for (var item : map(read("messages.yml").get("messages"), "messages").entrySet()) {
                if (!(item.getValue() instanceof String value) || value.isBlank())
                    throw new ConfigException("Сообщение должно быть строкой: " + item.getKey());
                messages.put(item.getKey(), value);
            }
            for (String key : List.of("command.status", "command.reload.ok", "command.reload.failed", "command.reload.restart", "command.no_permission", "system.ready"))
                if (!messages.containsKey(key)) throw new ConfigException("Отсутствует текст: " + key);

            Map<String, Boolean> defaults = new HashMap<>();
            for (var item : map(read("permissions.yml").get("defaults"), "defaults").entrySet()) {
                if (!(item.getValue() instanceof Boolean value)) throw new ConfigException("Default permission не boolean");
                String canonicalKey = requirePermission(item.getKey());
                if (value && !PLAYER_PERMISSIONS.contains(canonicalKey) && !FORMATTING_PERMISSIONS.contains(canonicalKey)) {
                    throw new ConfigException("Административные права требуют явного разрешения LP: " + canonicalKey);
                }
                defaults.put(canonicalKey, value);
            }
            Set<String> missingFormattingPermissions = new HashSet<>(FORMATTING_PERMISSIONS);
            missingFormattingPermissions.addAll(VOICE_CONTROL_PERMISSIONS);
            missingFormattingPermissions.addAll(Set.of("dmmessenger.voice.send", "dmmessenger.voice.receive"));
            missingFormattingPermissions.removeAll(defaults.keySet());
            for (String node : missingFormattingPermissions) defaults.put(node,
                    node.equals("dmmessenger.voice.send") || node.equals("dmmessenger.voice.receive"));
            Map<String, Object> report = read("reports.yml");
            integer(report, "page_size", 45, 45);
            Map<Integer, String> buttons = new HashMap<>();
            Map<String, Object> navigation = map(report.get("navigation"), "navigation");
            for (var entry : navigation.entrySet()) {
                Map<String, Object> button = map(entry.getValue(), "button");
                int slot = integer(button, "slot", 45, 53);
                String action = string(button, "action");
                if (!action.equals(BUTTONS.get(slot)) || buttons.put(slot, action) != null)
                    throw new ConfigException("Нарушена согласованная схема кнопок репортов");
                string(button, "material");
                string(button, "name");
            }
            // The two decorative slots share an action, but have separate YAML entries.
            if (buttons.size() != 9) throw new ConfigException("Навигация требует все слоты 45–53");
            MessengerOptions messengerOptions = loadMessengerOptions();
            Map<String, Object> security = read("security.yml");
            SecurityOptions securityOptions = SecurityOptions.parse(security);
            Set<String> missingMessages = new HashSet<>(ConfigSnapshot.CHAT_MESSAGES.keySet());
            missingMessages.add(ConfigSnapshot.FORMAT_NO_PERMISSION);
            missingMessages.removeAll(messages.keySet());
            Map<String, Object> messageTemplate = map(ConfigComments.yaml().load(ConfigComments.template("messages.yml", language)), "messages template");
            Map<String, Object> defaultMessages = map(messageTemplate.get("messages"), "messages");
            // Upgrade only exact old defaults in memory; administrator-owned YAML stays intact.
            messages.replace("command.status",
                    "DM Messenger: SQLite {sqlite}; каналов: {channels}; согласованных клиентов: {clients}.",
                    string(defaultMessages, "command.status"));
            messages.replace("command.reload.restart",
                    "DM Messenger: изменение параметров SQLite требует перезапуска. Конфигурация не применена.",
                    string(defaultMessages, "command.reload.restart"));
            for (String key : missingMessages) messages.put(key, string(defaultMessages, key));
            ConfigSnapshot snapshot = new ConfigSnapshot(db, channels, tabs, messages, defaults, buttons,
                    maxGroupsPerPlayer, maxGroupNameLength, groupChatFormat, messengerOptions, securityOptions, customNicknamePrefix);
            ConfigComments.update(directory, FILES, language, Map.of(
                    "permissions.yml", missingFormattingPermissions,
                    "messages.yml", missingMessages), security);
            return snapshot;
        } catch (ConfigException e) {
            throw e;
        } catch (Exception e) {
            throw new ConfigException("Ошибка чтения конфигурации: " + e.getMessage(), e);
        }
    }

    private MessengerOptions loadMessengerOptions() throws IOException {
        Path path = directory.resolve("messenger.yml");
        if (!Files.exists(path)) return MessengerOptions.DEFAULTS;
        Map<String, Object> raw = read("messenger.yml");
        boolean enabled = bool(raw, "enabled");
        int maxMsgLen = integer(raw, "max_message_length", 32, 2000);
        int pageSize = integer(raw, "history_page_size", 10, 100);
        boolean notice = bool(raw, "notice_on_join");
        Map<String, Object> voice = map(raw.get("voice"), "voice");
        boolean voiceEnabled = bool(voice, "enabled");
        boolean localChatVoice = voice.get("local_chat") == null || bool(voice, "local_chat");
        boolean globalChatVoice = voice.get("global_chat") == null || bool(voice, "global_chat");
        boolean adminChatVoice = voice.get("admin_chat") == null || bool(voice, "admin_chat");
        boolean groupsChatsVoice = voice.get("groups_chats") == null || bool(voice, "groups_chats");
        int maxVoiceSec = integer(voice, "max_duration_seconds", 5, 300);
        int cooldownSec = integer(voice, "cooldown_seconds", 0, 120);
        String storageDir = string(voice, "storage_dir");
        Path rel = Path.of(storageDir);
        if (rel.isAbsolute() || !directory.resolve(rel).normalize().startsWith(directory) || storageDir.isBlank()
                || storageDir.indexOf('\\') >= 0 || storageDir.indexOf(':') >= 0
                || java.util.stream.StreamSupport.stream(rel.spliterator(), false).anyMatch(part -> {
                    String name = part.toString();
                    return name.equals(".") || name.equals("..") || name.endsWith(".") || name.endsWith(" ");
                })) {
            throw new ConfigException("messenger.voice.storage_dir должен находиться внутри config/dmmessenger");
        }
        int maxMb = integer(voice, "max_storage_mb", 16, 10240);
        return new MessengerOptions(enabled, maxMsgLen, pageSize, notice,
                voiceEnabled, localChatVoice, globalChatVoice, adminChatVoice, groupsChatsVoice,
                maxVoiceSec, cooldownSec, storageDir, maxMb, raw.get("locator_heads") != null && bool(raw, "locator_heads"));
    }

    /** Persist only the requested voice switches; all other values and comments stay intact. */
    public void setChatVoice(boolean moderation, boolean enabled) {
        loaderContext(() -> {
            saveChatVoice(moderation, enabled);
            return null;
        });
    }

    private void saveChatVoice(boolean moderation, boolean enabled) {
        try {
            loadMessengerOptions(); // Reject invalid administrator-owned YAML before writing.
            Path path = directory.resolve("messenger.yml");
            String before = Files.readString(path, StandardCharsets.UTF_8);
            String language = ConfigComments.resolve(read("config.yml").getOrDefault("config_language", bootLanguage), locale);
            String after = ConfigComments.withChatVoice(before, moderation, enabled, language);
            if (!before.equals(after)) ConfigComments.write(path, after);
        } catch (IOException error) {
            throw new ConfigException("Cannot save voice chat settings", error);
        }
    }

    private static DatabaseOptions databaseOptions(Map<String, Object> values, String file) {
        DatabaseOptions defaults = new DatabaseOptions(file, 5000, 1024);
        Map<String, Object> settings = new LinkedHashMap<>(Map.ofEntries(
                Map.entry("type", defaults.backend()), Map.entry("mysql_host", defaults.mysqlHost()),
                Map.entry("mysql_port", defaults.mysqlPort()), Map.entry("mysql_database", defaults.mysqlDatabase()),
                Map.entry("mysql_username", defaults.mysqlUsername()), Map.entry("mysql_password", defaults.mysqlPassword()),
                Map.entry("mysql_ssl_mode", defaults.mysqlSslMode()), Map.entry("pool_size", defaults.poolSize()),
                Map.entry("worker_threads", defaults.workerThreads()),
                Map.entry("connection_timeout_ms", defaults.connectionTimeoutMillis())));
        settings.putAll(values);
        String backend = string(settings, "type").toLowerCase(java.util.Locale.ROOT);
        if (!Set.of("sqlite", "mysql").contains(backend)) throw new ConfigException("database.type must be sqlite or mysql");
        String host = string(settings, "mysql_host"), name = string(settings, "mysql_database");
        String username = string(settings, "mysql_username");
        if (!host.matches("[A-Za-z0-9._:\\[\\]-]{1,253}") || !name.matches("[A-Za-z0-9_]{1,64}")
                || !dmmessenger.security.InputRules.text(username, 128, false))
            throw new ConfigException("Invalid database MySQL host, database name or username");
        if (!(settings.get("mysql_password") instanceof String password) || password.length() > 4096)
            throw new ConfigException("database.mysql_password must be a quoted string of up to 4096 characters");
        String ssl = string(settings, "mysql_ssl_mode").toUpperCase(java.util.Locale.ROOT);
        if (!Set.of("DISABLED", "PREFERRED", "REQUIRED", "VERIFY_CA", "VERIFY_IDENTITY").contains(ssl))
            throw new ConfigException("Invalid database.mysql_ssl_mode");
        int poolSize = integer(settings, "pool_size", 1, 32);
        return new DatabaseOptions(file, integer(settings, "busy_timeout_ms", 100, 60_000),
                integer(settings, "queue_capacity", 16, 65_536), backend, host,
                integer(settings, "mysql_port", 1, 65535), name, username, password, ssl, poolSize,
                integer(settings, "worker_threads", 1, poolSize),
                integer(settings, "connection_timeout_ms", 250, 60_000));
    }

    private static <T> T loaderContext(java.util.function.Supplier<T> operation) {
        Thread thread = Thread.currentThread();
        ClassLoader previousLoader = thread.getContextClassLoader();
        // Forge resolves transformed parent types through the worker's context loader.
        thread.setContextClassLoader(ConfigLoader.class.getClassLoader());
        try {
            return operation.get();
        } finally {
            thread.setContextClassLoader(previousLoader);
        }
    }

    private Map<String, Object> read(String filename) throws IOException {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(30);
        options.setNestingDepthLimit(30);
        options.setCodePointLimit(1_048_576);
        try (Reader reader = Files.newBufferedReader(directory.resolve(filename), StandardCharsets.UTF_8)) {
            Map<String, Object> result = map(new Yaml(new SafeConstructor(options)).load(reader), filename);
            integer(result, "schema_version", 1, 1);
            return result;
        }
    }

    static boolean onOff(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof String s) {
            if (s.equalsIgnoreCase("on")) return true;
            if (s.equalsIgnoreCase("off")) return false;
        }
        throw new ConfigException("all_chat принимает только on/off");
    }

    private static Map<String, Object> map(Object value, String label) {
        if (!(value instanceof Map<?, ?> raw)) throw new ConfigException("Ожидается YAML map: " + label);
        Map<String, Object> result = new LinkedHashMap<>();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw new ConfigException("Ключ должен быть строкой: " + label);
            result.put(key, entry.getValue());
        }
        return result;
    }
    private static String string(Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof String s) || s.isBlank()) throw new ConfigException("Ожидается строка: " + key);
        return s;
    }
    private static String permission(Map<String, Object> map, String key) {
        return requirePermission(string(map, key));
    }
    private static String requirePermission(String node) {
        if (!node.matches("dmmessenger\\.[a-z][a-z0-9_.-]*"))
            throw new ConfigException("Permission должен начинаться с dmmessenger.: " + node);
        return node;
    }
    private static boolean bool(Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof Boolean b)) throw new ConfigException("Ожидается boolean: " + key);
        return b;
    }
    private static int integer(Map<String, Object> map, String key, int min, int max) {
        if (!(map.get(key) instanceof Number n) || n.doubleValue() != n.intValue()
                || n.intValue() < min || n.intValue() > max) throw new ConfigException("Некорректное число: " + key);
        return ((Number) map.get(key)).intValue();
    }
    private static List<String> strings(Object value, String label) {
        if (!(value instanceof List<?> raw)) throw new ConfigException("Ожидается список: " + label);
        List<String> result = new ArrayList<>();
        for (Object element : raw) {
            if (!(element instanceof String s)) throw new ConfigException("Ожидается строка в " + label);
            result.add(s);
        }
        return result;
    }
    private static String requireId(String value) {
        if (!ID.matcher(value).matches()) throw new ConfigException("Недопустимый ID: " + value);
        return value;
    }
}
