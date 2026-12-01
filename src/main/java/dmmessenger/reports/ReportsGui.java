package dmmessenger.reports;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.component.type.ProfileComponent;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.NamedScreenHandlerFactory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ScreenHandlerType;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;
import dmmessenger.database.SqliteStore;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Server-side 6x9 chest GUI for viewing reports, filtering by status, sorting, paginating,
 * changing report statuses, and teleporting to report coordinates.
 */
public final class ReportsGui {
    private static final int PAGE_SIZE = 45;
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault());

    private static final int COLOR_GOLD = 0xF5B942;
    private static final int COLOR_CYAN = 0x56CCF2;
    private static final int COLOR_GREEN = 0x6FCF97;
    private static final int COLOR_MUTED = 0x8C92A3;
    private static final int COLOR_TEXT = 0xECEFF4;
    private static final int COLOR_HINT = 0xA8B0C2;

    private ReportsGui() {
    }

    public static void open(
            ServerPlayerEntity player, SqliteStore store, UUID authorFilterOrNull,
            boolean canManageStatus, boolean canTeleport) {
        openPage(player, store, authorFilterOrNull, canManageStatus, canTeleport, "OPEN", true, 0);
    }

    private static void openPage(
            ServerPlayerEntity player, SqliteStore store, UUID authorFilterOrNull,
            boolean canManageStatus, boolean canTeleport, String statusFilter, boolean newestFirst, int page) {
        store.listReports(authorFilterOrNull, 250).whenComplete((all, error) ->
                player.getServer().execute(() -> {
                    if (error != null || player.isDisconnected()) return;

                    long openCount = all.stream().filter(r -> "OPEN".equals(r.status())).count();
                    long inProgressCount = all.stream().filter(r -> "IN_PROGRESS".equals(r.status())).count();
                    long resolvedCount = all.stream().filter(r -> "RESOLVED".equals(r.status())).count();

                    Comparator<SqliteStore.ReportSummary> order = Comparator.comparingLong(SqliteStore.ReportSummary::id);
                    if (newestFirst) order = order.reversed();

                    List<SqliteStore.ReportSummary> filtered = all.stream()
                            .filter(r -> statusFilter.equals(r.status()))
                            .sorted(order)
                            .toList();

                    int totalPages = Math.max(1, (filtered.size() + PAGE_SIZE - 1) / PAGE_SIZE);
                    int safePage = Math.max(0, Math.min(page, totalPages - 1));
                    String titleStatus = statusTitle(statusFilter);

                    SimpleInventory inv = new SimpleInventory(54);
                    int start = safePage * PAGE_SIZE;
                    List<SqliteStore.ReportSummary> pageItems =
                            filtered.subList(start, Math.min(filtered.size(), start + PAGE_SIZE));

                    for (int i = 0; i < pageItems.size(); i++) {
                        inv.setStack(i, buildReportHead(player.getServer(), pageItems.get(i), canManageStatus, canTeleport));
                    }

                    ItemStack filler = fillerPane();
                    inv.setStack(46, filler);
                    inv.setStack(52, filler);

                    inv.setStack(45, pageButton(safePage > 0, "◀ Назад",
                            safePage > 0 ? "К странице " + safePage : "Вы на первой странице"));
                    inv.setStack(47, filterItem(Items.WRITABLE_BOOK, "Открытые", COLOR_GOLD,
                            openCount, "OPEN".equals(statusFilter)));
                    inv.setStack(48, filterItem(Items.CLOCK, "В работе", COLOR_CYAN,
                            inProgressCount, "IN_PROGRESS".equals(statusFilter)));
                    inv.setStack(49, refreshItem(safePage + 1, totalPages, filtered.size()));
                    inv.setStack(50, filterItem(Items.EMERALD, "Решённые", COLOR_GREEN,
                            resolvedCount, "RESOLVED".equals(statusFilter)));
                    inv.setStack(51, sortItem(newestFirst));
                    inv.setStack(53, pageButton(safePage + 1 < totalPages, "Далее ▶",
                            safePage + 1 < totalPages ? "К странице " + (safePage + 2) : "Вы на последней странице"));

                    player.openHandledScreen(new NamedScreenHandlerFactory() {
                        @Override
                        public Text getDisplayName() {
                            return Text.literal("Обращения » " + titleStatus);
                        }

                        @Override
                        public ScreenHandler createMenu(int syncId, PlayerInventory playerInv, PlayerEntity p) {
                            return new ReportsContainerHandler(syncId, playerInv, inv,
                                    player, store, authorFilterOrNull, canManageStatus, canTeleport,
                                    statusFilter, newestFirst, safePage, totalPages, pageItems);
                        }
                    });
                }));
    }

    private static ItemStack buildReportHead(
            MinecraftServer server, SqliteStore.ReportSummary r, boolean canManageStatus, boolean canTeleport) {
        ItemStack head = new ItemStack(Items.PLAYER_HEAD);
        head.set(DataComponentTypes.PROFILE, resolveProfile(server, r));

        String statusLabel = statusTitle(r.status());
        int statusColor = statusColor(r.status());

        MutableText name = Text.literal(String.format("#%04d ", r.id())).setStyle(italicFalse(COLOR_GOLD))
                .append(Text.literal("• ").setStyle(italicFalse(COLOR_MUTED)))
                .append(Text.literal(r.authorName()).setStyle(italicFalse(COLOR_TEXT).withBold(true)))
                .append(Text.literal("  [" + statusLabel + "]").setStyle(italicFalse(statusColor)));
        head.set(DataComponentTypes.CUSTOM_NAME, name);

        List<Text> lore = new ArrayList<>();
        lore.add(Text.empty());
        for (String line : wrapText(r.body(), 38)) {
            lore.add(Text.literal(line).setStyle(italicFalse(COLOR_TEXT)));
        }
        lore.add(Text.empty());
        lore.add(kvLine("Дата", DATE_FMT.format(Instant.ofEpochMilli(r.createdAt()))));
        lore.add(kvLine("Мир", friendlyDimension(r.dimensionId())));
        lore.add(kvLine("Координаты", String.format("%.0f, %.0f, %.0f", r.x(), r.y(), r.z())));

        if (canManageStatus || canTeleport) {
            lore.add(Text.empty());
            if (canManageStatus) {
                String next = statusTitle(nextStatus(r.status()));
                lore.add(Text.literal("⚡ ЛКМ").setStyle(italicFalse(COLOR_GOLD))
                        .append(Text.literal(" — перевести в «" + next + "»").setStyle(italicFalse(COLOR_HINT))));
            }
            if (canTeleport) {
                lore.add(Text.literal("✦ ПКМ").setStyle(italicFalse(COLOR_CYAN))
                        .append(Text.literal(" — телепорт к месту").setStyle(italicFalse(COLOR_HINT))));
            }
        }
        head.set(DataComponentTypes.LORE, new LoreComponent(lore));
        return head;
    }

    private static ProfileComponent resolveProfile(MinecraftServer server, SqliteStore.ReportSummary r) {
        try {
            UUID uuid = UUID.fromString(r.authorUuid());
            ServerPlayerEntity online = server.getPlayerManager().getPlayer(uuid);
            if (online != null) {
                return new ProfileComponent(online.getGameProfile());
            }
            if (server.getUserCache() != null) {
                Optional<GameProfile> cached = server.getUserCache().getByUuid(uuid);
                if (cached.isPresent()) {
                    return new ProfileComponent(cached.get());
                }
            }
            return new ProfileComponent(Optional.of(r.authorName()), Optional.of(uuid), new PropertyMap());
        } catch (IllegalArgumentException ignored) {
            return new ProfileComponent(Optional.of(r.authorName()), Optional.empty(), new PropertyMap());
        }
    }

    private static ItemStack fillerPane() {
        ItemStack pane = new ItemStack(Items.GRAY_STAINED_GLASS_PANE);
        pane.set(DataComponentTypes.CUSTOM_NAME, Text.literal(" ").setStyle(italicFalse(COLOR_MUTED)));
        return pane;
    }

    private static ItemStack pageButton(boolean active, String label, String hint) {
        ItemStack stack = new ItemStack(active ? Items.ARROW : Items.LIGHT_GRAY_STAINED_GLASS_PANE);
        stack.set(DataComponentTypes.CUSTOM_NAME,
                Text.literal(label).setStyle(italicFalse(active ? COLOR_GOLD : COLOR_MUTED).withBold(active)));
        stack.set(DataComponentTypes.LORE, new LoreComponent(List.of(
                Text.literal(hint).setStyle(italicFalse(COLOR_HINT))
        )));
        return stack;
    }

    private static ItemStack filterItem(Item item, String title, int color, long count, boolean selected) {
        ItemStack stack = new ItemStack(item);
        MutableText name = Text.literal((selected ? "▶ " : "") + title)
                .setStyle(italicFalse(color).withBold(selected))
                .append(Text.literal(" (" + count + ")").setStyle(italicFalse(COLOR_MUTED).withBold(false)));
        stack.set(DataComponentTypes.CUSTOM_NAME, name);
        stack.set(DataComponentTypes.LORE, new LoreComponent(List.of(
                Text.literal(selected ? "✔ Выбрана эта категория" : "Нажмите, чтобы отфильтровать")
                        .setStyle(italicFalse(selected ? COLOR_GREEN : COLOR_HINT))
        )));
        if (selected) {
            stack.set(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        return stack;
    }

    private static ItemStack refreshItem(int page, int totalPages, int count) {
        ItemStack stack = new ItemStack(Items.COMPASS);
        stack.set(DataComponentTypes.CUSTOM_NAME,
                Text.literal("Обновить список").setStyle(italicFalse(COLOR_TEXT).withBold(true)));
        stack.set(DataComponentTypes.LORE, new LoreComponent(List.of(
                kvLine("Страница", page + " / " + totalPages),
                kvLine("В категории", Integer.toString(count)),
                Text.empty(),
                Text.literal("Нажмите для обновления").setStyle(italicFalse(COLOR_HINT))
        )));
        return stack;
    }

    private static ItemStack sortItem(boolean newestFirst) {
        ItemStack stack = new ItemStack(Items.HOPPER);
        stack.set(DataComponentTypes.CUSTOM_NAME,
                Text.literal("Сортировка").setStyle(italicFalse(COLOR_CYAN).withBold(true)));
        stack.set(DataComponentTypes.LORE, new LoreComponent(List.of(
                kvLine("Порядок", newestFirst ? "Сначала новые" : "Сначала старые"),
                Text.empty(),
                Text.literal("Нажмите, чтобы переключить").setStyle(italicFalse(COLOR_HINT))
        )));
        return stack;
    }

    private static Text kvLine(String key, String value) {
        return Text.literal("▸ " + key + ": ").setStyle(italicFalse(COLOR_MUTED))
                .append(Text.literal(value).setStyle(italicFalse(COLOR_TEXT)));
    }

    private static Style italicFalse(int rgb) {
        return Style.EMPTY.withItalic(false).withColor(rgb);
    }

    private static String statusTitle(String status) {
        return switch (status) {
            case "IN_PROGRESS" -> "В работе";
            case "RESOLVED" -> "Решённые";
            default -> "Открытые";
        };
    }

    private static int statusColor(String status) {
        return switch (status) {
            case "IN_PROGRESS" -> COLOR_CYAN;
            case "RESOLVED" -> COLOR_GREEN;
            default -> COLOR_GOLD;
        };
    }

    private static String nextStatus(String current) {
        return switch (current) {
            case "OPEN" -> "IN_PROGRESS";
            case "IN_PROGRESS" -> "RESOLVED";
            default -> "OPEN";
        };
    }

    private static String friendlyDimension(String dimensionId) {
        if (dimensionId == null) return "неизвестно";
        return switch (dimensionId) {
            case "minecraft:overworld" -> "Верхний мир";
            case "minecraft:the_nether" -> "Незер";
            case "minecraft:the_end" -> "Энд";
            default -> dimensionId;
        };
    }

    private static List<String> wrapText(String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) return lines;
        String[] words = text.split("\\s+");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            if (!current.isEmpty() && current.length() + 1 + word.length() > maxWidth) {
                lines.add(current.toString());
                current.setLength(0);
            }
            if (!current.isEmpty()) current.append(' ');
            current.append(word);
        }
        if (!current.isEmpty()) lines.add(current.toString());
        return lines;
    }

    private static final class ReportsContainerHandler extends GenericContainerScreenHandler {
        private final ServerPlayerEntity viewer;
        private final SqliteStore store;
        private final UUID authorFilter;
        private final boolean canManageStatus;
        private final boolean canTeleport;
        private final String statusFilter;
        private final boolean newestFirst;
        private final int page;
        private final int totalPages;
        private final List<SqliteStore.ReportSummary> pageReports;

        ReportsContainerHandler(
                int syncId, PlayerInventory playerInventory, Inventory inventory,
                ServerPlayerEntity viewer, SqliteStore store, UUID authorFilter,
                boolean canManageStatus, boolean canTeleport, String statusFilter,
                boolean newestFirst, int page, int totalPages,
                List<SqliteStore.ReportSummary> pageReports) {
            super(ScreenHandlerType.GENERIC_9X6, syncId, playerInventory, inventory, 6);
            this.viewer = viewer;
            this.store = store;
            this.authorFilter = authorFilter;
            this.canManageStatus = canManageStatus;
            this.canTeleport = canTeleport;
            this.statusFilter = statusFilter;
            this.newestFirst = newestFirst;
            this.page = page;
            this.totalPages = totalPages;
            this.pageReports = pageReports;
        }

        @Override
        public void onSlotClick(int slotIndex, int button, SlotActionType actionType, PlayerEntity player) {
            if (slotIndex < 0 || slotIndex >= 54) return;
            if (slotIndex < pageReports.size()) {
                SqliteStore.ReportSummary report = pageReports.get(slotIndex);
                if (button == 1 && canTeleport) {
                    teleportToReport(report);
                    return;
                }
                if (button == 0 && canManageStatus) {
                    String next = nextStatus(report.status());
                    store.updateReportStatus(report.id(), viewer.getUuid(), viewer.getName().getString(), next)
                            .whenComplete((ok, err) -> viewer.getServer().execute(() -> {
                                if (err == null && Boolean.TRUE.equals(ok)) {
                                    viewer.playSoundToPlayer(SoundEvents.UI_BUTTON_CLICK.value(), SoundCategory.MASTER, 0.5F, 1.2F);
                                    openPage(viewer, store, authorFilter, canManageStatus, canTeleport, statusFilter, newestFirst, page);
                                }
                            }));
                }
                return;
            }
            if (slotIndex == 45 && page > 0) {
                playClick();
                openPage(viewer, store, authorFilter, canManageStatus, canTeleport, statusFilter, newestFirst, page - 1);
            } else if (slotIndex == 47) {
                playClick();
                openPage(viewer, store, authorFilter, canManageStatus, canTeleport, "OPEN", newestFirst, 0);
            } else if (slotIndex == 48) {
                playClick();
                openPage(viewer, store, authorFilter, canManageStatus, canTeleport, "IN_PROGRESS", newestFirst, 0);
            } else if (slotIndex == 49) {
                playClick();
                openPage(viewer, store, authorFilter, canManageStatus, canTeleport, statusFilter, newestFirst, page);
            } else if (slotIndex == 50) {
                playClick();
                openPage(viewer, store, authorFilter, canManageStatus, canTeleport, "RESOLVED", newestFirst, 0);
            } else if (slotIndex == 51) {
                playClick();
                openPage(viewer, store, authorFilter, canManageStatus, canTeleport, statusFilter, !newestFirst, 0);
            } else if (slotIndex == 53 && page + 1 < totalPages) {
                playClick();
                openPage(viewer, store, authorFilter, canManageStatus, canTeleport, statusFilter, newestFirst, page + 1);
            }
        }

        private void teleportToReport(SqliteStore.ReportSummary report) {
            Identifier dimId = Identifier.tryParse(report.dimensionId());
            if (dimId == null) return;
            RegistryKey<World> key = RegistryKey.of(RegistryKeys.WORLD, dimId);
            ServerWorld targetWorld = viewer.getServer().getWorld(key);
            if (targetWorld == null) return;

            viewer.closeHandledScreen();
            viewer.teleport(targetWorld, report.x(), report.y(), report.z(), viewer.getYaw(), viewer.getPitch());
            viewer.playSoundToPlayer(SoundEvents.ENTITY_ENDERMAN_TELEPORT, SoundCategory.MASTER, 0.7F, 1.0F);
            viewer.sendMessage(Text.literal("[DM] ").setStyle(Style.EMPTY.withColor(COLOR_GOLD))
                    .append(Text.literal("Телепортация к репорту #" + report.id()
                            + String.format(" (%.0f, %.0f, %.0f)", report.x(), report.y(), report.z()))
                            .setStyle(Style.EMPTY.withColor(COLOR_TEXT))), false);
        }

        private void playClick() {
            viewer.playSoundToPlayer(SoundEvents.UI_BUTTON_CLICK.value(), SoundCategory.MASTER, 0.5F, 1.0F);
        }

        @Override
        public ItemStack quickMove(PlayerEntity player, int slot) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean canUse(PlayerEntity player) {
            return true;
        }
    }
}
