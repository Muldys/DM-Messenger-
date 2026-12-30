package dmmessenger.paper;

import dmmessenger.moderation.ModerationRepository.ReportSummary;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Paper items and Adventure components matching the existing Fabric 6x9 report chest. */
final class PaperReportsInventory implements PaperReportsMenu.View {
    private static final int GOLD = 0xF5B942, CYAN = 0x56CCF2, GREEN = 0x6FCF97;
    private static final int MUTED = 0x8C92A3, TEXT = 0xECEFF4, HINT = 0xA8B0C2;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
            .withZone(ZoneId.systemDefault());
    private final JavaPlugin plugin;

    private static final class Holder implements InventoryHolder {
        Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    PaperReportsInventory(JavaPlugin plugin) { this.plugin = plugin; }
    @Override public Inventory top(Player player) { return player.getOpenInventory().getTopInventory(); }
    @Override public boolean owns(Inventory inventory) { return inventory.getHolder(false) instanceof Holder; }
    @Override public void open(Player player, Inventory inventory) { player.openInventory(inventory); }
    @Override public void close(Player player) { player.closeInventory(); }
    @Override public void defer(Runnable action) { plugin.getServer().getScheduler().runTask(plugin, action); }
    @Override public void sound(Player player) { player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, .5F, 1F); }

    @Override public Inventory create(Player player, PaperReportsMenu.Page page, boolean manage, boolean teleport) {
        Holder holder = new Holder();
        Inventory inventory = plugin.getServer().createInventory(holder, 54, Component.text("Обращения » " + title(page.status())));
        holder.inventory = inventory;
        for (int i = 0; i < page.reports().size(); i++) inventory.setItem(i, head(page.reports().get(i), manage, teleport));
        inventory.setItem(46, item(Material.GRAY_STAINED_GLASS_PANE, text(" ", MUTED), List.of()));
        inventory.setItem(52, item(Material.GRAY_STAINED_GLASS_PANE, text(" ", MUTED), List.of()));
        inventory.setItem(45, pageButton(page.number() > 0, "◀ Назад",
                page.number() > 0 ? "К странице " + page.number() : "Вы на первой странице"));
        inventory.setItem(47, filter(Material.WRITABLE_BOOK, "Открытые", GOLD, page.open(), "OPEN".equals(page.status())));
        inventory.setItem(48, filter(Material.CLOCK, "В работе", CYAN, page.inProgress(), "IN_PROGRESS".equals(page.status())));
        inventory.setItem(49, item(Material.COMPASS, text("Обновить список", TEXT).decorate(TextDecoration.BOLD), List.of(
                key("Страница", (page.number() + 1) + " / " + page.totalPages()), key("В категории", "" + page.count()),
                Component.empty(), text("Нажмите для обновления", HINT))));
        inventory.setItem(50, filter(Material.EMERALD, "Решённые", GREEN, page.resolved(), "RESOLVED".equals(page.status())));
        inventory.setItem(51, item(Material.HOPPER, text("Сортировка", CYAN).decorate(TextDecoration.BOLD), List.of(
                key("Порядок", page.newestFirst() ? "Сначала новые" : "Сначала старые"), Component.empty(),
                text("Нажмите, чтобы переключить", HINT))));
        inventory.setItem(53, pageButton(page.number() + 1 < page.totalPages(), "Далее ▶",
                page.number() + 1 < page.totalPages() ? "К странице " + (page.number() + 2) : "Вы на последней странице"));
        return inventory;
    }

    private ItemStack head(ReportSummary report, boolean manage, boolean teleport) {
        var name = text(String.format("#%04d ", report.id()), GOLD).append(text("• ", MUTED))
                .append(text(report.authorName(), TEXT).decorate(TextDecoration.BOLD))
                .append(text("  [" + title(report.status()) + "]", color(report.status())));
        List<Component> lore = new ArrayList<>();
        lore.add(Component.empty());
        for (String line : wrap(report.body(), 38)) lore.add(text(line, TEXT));
        lore.add(Component.empty());
        lore.add(key("Тип", report.targetUuid() == null ? "Обращение по серверу" : "Жалоба на игрока"));
        if (report.targetUuid() != null) lore.add(key("Нарушитель", report.targetName() == null ? "Не указан" : report.targetName()));
        if ("IN_PROGRESS".equals(report.status()) || "RESOLVED".equals(report.status()))
            lore.add(key("Взял в работу", report.assignedModeratorName() == null ? "Не указано" : report.assignedModeratorName()));
        if ("RESOLVED".equals(report.status()))
            lore.add(key("Решил", report.resolvedModeratorName() == null ? "Не указано" : report.resolvedModeratorName()));
        lore.add(key("Дата", DATE.format(Instant.ofEpochMilli(report.createdAt()))));
        lore.add(key("Мир", dimension(report.dimensionId())));
        lore.add(key("Координаты", String.format("%.0f, %.0f, %.0f", report.x(), report.y(), report.z())));
        if (manage || teleport) lore.add(Component.empty());
        if (manage) lore.add(text("⚡ ЛКМ", GOLD).append(text(" — перевести в «" + title(PaperReportsMenu.nextStatus(report.status())) + "»", HINT)));
        if (teleport) {
            lore.add(text("✦ ПКМ", CYAN).append(text(report.targetUuid() == null ? " — телепорт к месту" : " — телепорт к нарушителю", HINT)));
            lore.add(text("✦ Shift + ПКМ", CYAN).append(text(" — телепорт к автору репорта", HINT)));
        }
        ItemStack head = item(Material.PLAYER_HEAD, name, lore);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        try {
            UUID uuid = UUID.fromString(report.authorUuid());
            Player online = plugin.getServer().getPlayer(uuid);
            // Reuse online textures, otherwise use a UUID profile. Never resolve account identity from display text.
            meta.setPlayerProfile(online != null ? online.getPlayerProfile()
                    : plugin.getServer().createProfile(uuid,
                    report.authorName().matches("[A-Za-z0-9_]{1,16}") ? report.authorName() : null));
        } catch (IllegalArgumentException ignored) { /* Legacy malformed author UUID: retain the generic head. */ }
        head.setItemMeta(meta);
        return head;
    }

    private static ItemStack pageButton(boolean active, String label, String hint) {
        return item(active ? Material.ARROW : Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                text(label, active ? GOLD : MUTED).decoration(TextDecoration.BOLD, active), List.of(text(hint, HINT)));
    }

    private static ItemStack filter(Material material, String title, int color, long count, boolean selected) {
        ItemStack item = item(material, text((selected ? "▶ " : "") + title, color).decoration(TextDecoration.BOLD, selected)
                .append(text(" (" + count + ")", MUTED).decoration(TextDecoration.BOLD, false)),
                List.of(text(selected ? "✔ Выбрана эта категория" : "Нажмите, чтобы отфильтровать", selected ? GREEN : HINT)));
        var meta = item.getItemMeta();
        if (selected) {
            meta.addEnchant(Enchantment.DURABILITY, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        }
        item.setItemMeta(meta);
        return item;
    }

    private static ItemStack item(Material material, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(material);
        var meta = item.getItemMeta();
        meta.displayName(name);
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private static Component text(String text, int color) {
        return Component.text(text, TextColor.color(color)).decoration(TextDecoration.ITALIC, false);
    }
    private static Component key(String key, String value) { return text("▸ " + key + ": ", MUTED).append(text(value, TEXT)); }
    private static int color(String status) {
        return switch (status) { case "IN_PROGRESS" -> CYAN; case "RESOLVED" -> GREEN; default -> GOLD; };
    }
    private static String title(String status) {
        return switch (status) { case "IN_PROGRESS" -> "В работе"; case "RESOLVED" -> "Решённые"; default -> "Открытые"; };
    }
    private static String dimension(String id) {
        if (id == null) return "неизвестно";
        return switch (id) { case "minecraft:overworld" -> "Верхний мир"; case "minecraft:the_nether" -> "Незер";
            case "minecraft:the_end" -> "Энд"; default -> id; };
    }
    static List<String> wrap(String body, int width) {
        // Bound long unbroken words too; split only on Unicode code point boundaries.
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        int length = 0;
        for (String word : body.split("\\s+")) {
            if (word.isEmpty()) continue;
            if (length > 0 && length + 1 + word.codePointCount(0, word.length()) > width) {
                lines.add(line.toString()); line.setLength(0); length = 0;
            }
            if (length > 0) { line.append(' '); length++; }
            for (int codePoint : word.codePoints().toArray()) {
                if (length == width) { lines.add(line.toString()); line.setLength(0); length = 0; }
                line.appendCodePoint(codePoint); length++;
            }
        }
        if (!line.isEmpty()) lines.add(line.toString());
        return lines;
    }
}
