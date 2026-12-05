package dmmessenger.paper;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Optional PlaceholderAPI expansion for trusted server chat templates. */
final class PaperPlaceholders {
    private static final String PLUGIN_NAME = "PlaceholderAPI";
    private static final Pattern PLACEHOLDER = Pattern.compile("%[^%_\\s]+_[^%]*%");
    private static final int MAX_EXPANSIONS = 32;
    private static final int MAX_TEMPLATE_LENGTH = 8192;
    private static final char WORD_JOINER = '\u2060';

    private final Logger logger;
    private final BooleanSupplier available;
    private final BiFunction<Player, String, String> resolve;
    private boolean warned;

    PaperPlaceholders(Logger logger, BooleanSupplier available, BiFunction<Player, String, String> resolve) {
        this.logger = logger;
        this.available = available;
        this.resolve = resolve;
    }

    static PaperPlaceholders create(Plugin owner) {
        Plugin dependency = owner.getServer().getPluginManager().getPlugin(PLUGIN_NAME);
        if (dependency == null || !dependency.isEnabled()) {
            return new PaperPlaceholders(owner.getLogger(), () -> false, (player, token) -> token);
        }
        owner.getLogger().info("Enabled PlaceholderAPI " + dependency.getPluginMeta().getVersion() + " for chat templates.");
        return new PaperPlaceholders(owner.getLogger(),
                () -> owner.getServer().isPrimaryThread() && dependency.isEnabled(), Hook::expand);
    }

    String expand(Player player, String template) {
        if (template == null || template.length() > MAX_TEMPLATE_LENGTH || template.indexOf('%') < 0
                || !available.getAsBoolean()) return template;

        var matches = PLACEHOLDER.matcher(template);
        StringBuilder result = null;
        int cursor = 0;
        int length = template.length();
        for (int count = 0; count < MAX_EXPANSIONS && matches.find(); count++) {
            String token = matches.group();
            String value = resolveToken(player, token);
            if (value == null || value.length() > MAX_TEMPLATE_LENGTH || value.equals(token)) continue;
            String literal = shield(value);
            int newLength = length - token.length() + literal.length();
            if (newLength > MAX_TEMPLATE_LENGTH) continue;
            if (result == null) result = new StringBuilder(newLength);
            result.append(template, cursor, matches.start()).append(literal);
            cursor = matches.end();
            length = newLength;
        }
        return result == null ? template : result.append(template, cursor, template.length()).toString();
    }

    private String resolveToken(Player player, String token) {
        try {
            return resolve.apply(player, token);
        } catch (RuntimeException | LinkageError error) {
            if (!warned) {
                warned = true;
                logger.log(Level.WARNING, "PlaceholderAPI expansion failed. Unresolved tokens stay as written.", error);
            }
            return token;
        }
    }

    private static String shield(String value) {
        // Keep braces visible while preventing DM tokens within or across expansion boundaries.
        StringBuilder literal = new StringBuilder(value.length() + 2).append(WORD_JOINER);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            literal.append(character);
            if (character == '{') literal.append(WORD_JOINER);
        }
        return literal.append(WORD_JOINER).toString();
    }

    /** Loaded only after Paper reports that the soft dependency is enabled. */
    private static final class Hook {
        private static String expand(Player player, String token) {
            return PlaceholderAPI.setPlaceholders(player, token);
        }
    }
}
