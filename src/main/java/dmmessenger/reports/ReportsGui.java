package dmmessenger.reports;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;
import dmmessenger.database.SqliteStore;
import dmmessenger.format.ChatFormatter;
import dmmessenger.permissions.PermissionService;
import dmmessenger.security.RequestGuard.Action;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Server-side 6x9 chest GUI for viewing reports, filtering by status, sorting, paginating,
 * changing report statuses, and teleporting to report players or coordinates.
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

    /** Revoke only our menu, leaving authentication plugins' own inventories intact. */
    public static void closeIfOpen(ServerPlayer player) {
        if (player.containerMenu instanceof ReportsContainerHandler) player.closeContainer();
    }

    public record SavedPosition(Identifier dimension, double x, double y, double z) { }

    public static void open(
            ServerPlayer player, SqliteStore store, PermissionService permissions,
            UUID authorFilter, boolean readOnly, BooleanSupplier runtimeOpen, Predicate<Action> allowRequest,
            Function<UUID, CompletableFuture<SavedPosition>> loadSavedPosition) {
        ReportsView view = new ReportsView(player, store, permissions, authorFilter, readOnly, runtimeOpen,
                allowRequest, loadSavedPosition);
        openPage(view, player.containerMenu, "OPEN", true, 0);
    }

    private static void openPage(ReportsView view, AbstractContainerMenu previous, String statusFilter,
                                 boolean newestFirst, int page) {
        if (!view.isCurrent(previous) || !view.canView() || !view.allowRequest().test(Action.READ)) return;
        ServerPlayer player = view.player();
        view.store().listReports(view.authorFilter(), 250).whenComplete((all, error) ->
                player.level().getServer().execute(() -> {
                    if (!view.isCurrent(previous) || !view.canView()) return;
                    if (error != null) {
                        view.sendError("Не удалось загрузить список репортов.");
                        return;
                    }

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

                    SimpleContainer inv = new SimpleContainer(54);
                    int start = safePage * PAGE_SIZE;
                    List<SqliteStore.ReportSummary> pageItems =
                            filtered.subList(start, Math.min(filtered.size(), start + PAGE_SIZE));

                    boolean canManageStatus = view.canManageStatus();
                    boolean canTeleport = view.canTeleport();
                    for (int i = 0; i < pageItems.size(); i++) {
                        inv.setItem(i, buildReportHead(player.level().getServer(), pageItems.get(i), canManageStatus, canTeleport));
                    }

                    ItemStack filler = fillerPane();
                    inv.setItem(46, filler);
                    inv.setItem(52, filler);

                    inv.setItem(45, pageButton(safePage > 0, "◀ Назад",
                            safePage > 0 ? "К странице " + safePage : "Вы на первой странице"));
                    inv.setItem(47, filterItem(Items.WRITABLE_BOOK, "Открытые", COLOR_GOLD,
                            openCount, "OPEN".equals(statusFilter)));
                    inv.setItem(48, filterItem(Items.CLOCK, "В работе", COLOR_CYAN,
                            inProgressCount, "IN_PROGRESS".equals(statusFilter)));
                    inv.setItem(49, refreshItem(safePage + 1, totalPages, filtered.size()));
                    inv.setItem(50, filterItem(Items.EMERALD, "Решённые", COLOR_GREEN,
                            resolvedCount, "RESOLVED".equals(statusFilter)));
                    inv.setItem(51, sortItem(newestFirst));
                    inv.setItem(53, pageButton(safePage + 1 < totalPages, "Далее ▶",
                            safePage + 1 < totalPages ? "К странице " + (safePage + 2) : "Вы на последней странице"));

                    player.openMenu(new MenuProvider() {
                        @Override
                        public Component getDisplayName() {
                            return Component.literal("Обращения » " + titleStatus);
                        }

                        @Override
                        public AbstractContainerMenu createMenu(int syncId, Inventory playerInv, Player p) {
                            return new ReportsContainerHandler(syncId, playerInv, inv, view,
                                    statusFilter, newestFirst, safePage, totalPages, pageItems);
                        }
                    });
                }));
    }

    private static ItemStack buildReportHead(
            MinecraftServer server, SqliteStore.ReportSummary r, boolean canManageStatus, boolean canTeleport) {
        ItemStack head = new ItemStack(Items.PLAYER_HEAD);
        head.set(DataComponents.PROFILE, resolveProfile(server, r));

        String statusLabel = statusTitle(r.status());
        int statusColor = statusColor(r.status());

        MutableComponent name = Component.literal(String.format("#%04d ", r.id())).setStyle(italicFalse(COLOR_GOLD))
                .append(Component.literal("• ").setStyle(italicFalse(COLOR_MUTED)))
                .append(Component.literal(r.authorName()).setStyle(italicFalse(COLOR_TEXT).withBold(true)))
                .append(Component.literal("  [" + statusLabel + "]").setStyle(italicFalse(statusColor)));
        head.set(DataComponents.CUSTOM_NAME, name);

        List<Component> lore = new ArrayList<>();
        lore.add(Component.empty());
        boolean hasTarget = r.targetUuid() != null;
        lore.add(kvLine("Тип", hasTarget ? "На игрока" : "На сервер"));
        if (hasTarget && r.targetName() != null) {
            lore.add(kvLine("Игрок", r.targetName()));
        }
        for (String line : wrapText(r.body(), 38)) {
            lore.add(Component.literal(line).setStyle(italicFalse(COLOR_TEXT)));
        }
        lore.add(Component.empty());
        lore.add(kvLine("Дата", DATE_FMT.format(Instant.ofEpochMilli(r.createdAt()))));
        lore.add(kvLine("Мир", friendlyDimension(r.dimensionId())));
        lore.add(kvLine("Координаты", String.format("%.0f, %.0f, %.0f", r.x(), r.y(), r.z())));
        if (("IN_PROGRESS".equals(r.status()) || "RESOLVED".equals(r.status())) && r.assignedModeratorName() != null) {
            lore.add(kvLine("Взял в работу", r.assignedModeratorName()));
        }
        if ("RESOLVED".equals(r.status()) && r.resolvedModeratorName() != null) {
            lore.add(kvLine("Решил", r.resolvedModeratorName()));
        }

        if (canManageStatus || canTeleport) {
            lore.add(Component.empty());
            if (canManageStatus) {
                String next = statusTitle(nextStatus(r.status()));
                lore.add(Component.literal("⚡ ЛКМ").setStyle(italicFalse(COLOR_GOLD))
                        .append(Component.literal(" — перевести в «" + next + "»").setStyle(italicFalse(COLOR_HINT))));
            }
            if (canTeleport) {
                lore.add(Component.literal("✦ ПКМ").setStyle(italicFalse(COLOR_CYAN))
                        .append(Component.literal(hasTarget ? " — телепорт к игроку" : " — телепорт к месту")
                                .setStyle(italicFalse(COLOR_HINT))));
                lore.add(Component.literal("✦ Shift+ПКМ").setStyle(italicFalse(COLOR_CYAN))
                        .append(Component.literal(" — телепорт к автору").setStyle(italicFalse(COLOR_HINT))));
            }
        }
        head.set(DataComponents.LORE, new ItemLore(lore));
        return head;
    }

    private static ResolvableProfile resolveProfile(MinecraftServer server, SqliteStore.ReportSummary r) {
        try {
            UUID uuid = UUID.fromString(r.authorUuid());
            ServerPlayer online = server.getPlayerList().getPlayer(uuid);
            if (online != null) {
                return ResolvableProfile.createResolved(online.getGameProfile());
            }
            // The component resolves through the skin cache asynchronously; never block menu opening on an account lookup.
            return ResolvableProfile.createUnresolved(uuid);
        } catch (IllegalArgumentException ignored) {
            return ResolvableProfile.createUnresolved(r.authorName());
        }
    }

    private static void playNotifySound(ServerPlayer player, SoundEvent sound, float volume, float pitch) {
        player.connection.send(new ClientboundSoundPacket(Holder.direct(sound), SoundSource.MASTER,
                player.getX(), player.getY(), player.getZ(), volume, pitch, player.getRandom().nextLong()));
    }

    private static ItemStack fillerPane() {
        ItemStack pane = new ItemStack(Items.STAINED_GLASS_PANE.gray());
        pane.set(DataComponents.CUSTOM_NAME, Component.literal(" ").setStyle(italicFalse(COLOR_MUTED)));
        return pane;
    }

    private static ItemStack pageButton(boolean active, String label, String hint) {
        ItemStack stack = new ItemStack(active ? Items.ARROW : Items.STAINED_GLASS_PANE.lightGray());
        stack.set(DataComponents.CUSTOM_NAME,
                Component.literal(label).setStyle(italicFalse(active ? COLOR_GOLD : COLOR_MUTED).withBold(active)));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal(hint).setStyle(italicFalse(COLOR_HINT))
        )));
        return stack;
    }

    private static ItemStack filterItem(Item item, String title, int color, long count, boolean selected) {
        ItemStack stack = new ItemStack(item);
        MutableComponent name = Component.literal((selected ? "▶ " : "") + title)
                .setStyle(italicFalse(color).withBold(selected))
                .append(Component.literal(" (" + count + ")").setStyle(italicFalse(COLOR_MUTED).withBold(false)));
        stack.set(DataComponents.CUSTOM_NAME, name);
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal(selected ? "✔ Выбрана эта категория" : "Нажмите, чтобы отфильтровать")
                        .setStyle(italicFalse(selected ? COLOR_GREEN : COLOR_HINT))
        )));
        if (selected) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        return stack;
    }

    private static ItemStack refreshItem(int page, int totalPages, int count) {
        ItemStack stack = new ItemStack(Items.COMPASS);
        stack.set(DataComponents.CUSTOM_NAME,
                Component.literal("Обновить список").setStyle(italicFalse(COLOR_TEXT).withBold(true)));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                kvLine("Страница", page + " / " + totalPages),
                kvLine("В категории", Integer.toString(count)),
                Component.empty(),
                Component.literal("Нажмите для обновления").setStyle(italicFalse(COLOR_HINT))
        )));
        return stack;
    }

    private static ItemStack sortItem(boolean newestFirst) {
        ItemStack stack = new ItemStack(Items.HOPPER);
        stack.set(DataComponents.CUSTOM_NAME,
                Component.literal("Сортировка").setStyle(italicFalse(COLOR_CYAN).withBold(true)));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                kvLine("Порядок", newestFirst ? "Сначала новые" : "Сначала старые"),
                Component.empty(),
                Component.literal("Нажмите, чтобы переключить").setStyle(italicFalse(COLOR_HINT))
        )));
        return stack;
    }

    private static Component kvLine(String key, String value) {
        return Component.literal("▸ " + key + ": ").setStyle(italicFalse(COLOR_MUTED))
                .append(Component.literal(value).setStyle(italicFalse(COLOR_TEXT)));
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

    private record ReportsView(ServerPlayer player, SqliteStore store, PermissionService permissions,
                               UUID authorFilter, boolean readOnly, BooleanSupplier runtimeOpen,
                               Predicate<Action> allowRequest,
                               Function<UUID, CompletableFuture<SavedPosition>> loadSavedPosition) {
        private boolean isCurrent(AbstractContainerMenu screen) {
            return player.containerMenu == screen && isConnected();
        }

        private boolean isConnected() {
            return runtimeOpen.getAsBoolean() && !player.hasDisconnected()
                    && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
        }

        private boolean canView() {
            String permission = authorFilter == null ? "dmmessenger.report.view.all" : "dmmessenger.report.view.own";
            return permissions.allowed(player, permission);
        }

        private boolean canManageStatus() {
            return !readOnly && permissions.allowed(player, "dmmessenger.report.status");
        }

        private boolean canTeleport() {
            return !readOnly && permissions.allowed(player, "dmmessenger.report.teleport");
        }

        private void sendError(String message) {
            player.sendSystemMessage(ChatFormatter.notice("§c[DM] " + message));
        }
    }

    private static final class ReportsContainerHandler extends ChestMenu {
        private final ReportsView view;
        private final String statusFilter;
        private final boolean newestFirst;
        private final int page;
        private final int totalPages;
        private final List<SqliteStore.ReportSummary> pageReports;
        private boolean statusUpdatePending;

        ReportsContainerHandler(
                int syncId, Inventory playerInventory, Container inventory, ReportsView view,
                String statusFilter, boolean newestFirst, int page, int totalPages,
                List<SqliteStore.ReportSummary> pageReports) {
            super(MenuType.GENERIC_9x6, syncId, playerInventory, inventory, 6);
            this.view = view;
            this.statusFilter = statusFilter;
            this.newestFirst = newestFirst;
            this.page = page;
            this.totalPages = totalPages;
            this.pageReports = pageReports;
        }

        @Override
        public void clicked(int slotIndex, int button, ContainerInput actionType, Player player) {
            if (slotIndex < 0 || slotIndex >= 54) return;
            if (player != view.player() || !view.isCurrent(this) || !view.canView()) return;
            if (slotIndex < pageReports.size()) {
                SqliteStore.ReportSummary report = pageReports.get(slotIndex);
                if (button == 1 && (actionType == ContainerInput.PICKUP || actionType == ContainerInput.QUICK_MOVE)) {
                    if (view.canTeleport()) teleportToReport(report, actionType == ContainerInput.QUICK_MOVE);
                } else if (button == 0 && actionType == ContainerInput.PICKUP && view.canManageStatus()) {
                    changeStatus(report);
                }
                return;
            }
            if (actionType != ContainerInput.PICKUP) return;
            if (slotIndex == 45 && page > 0) {
                navigate(statusFilter, newestFirst, page - 1);
            } else if (slotIndex == 47) {
                navigate("OPEN", newestFirst, 0);
            } else if (slotIndex == 48) {
                navigate("IN_PROGRESS", newestFirst, 0);
            } else if (slotIndex == 49) {
                navigate(statusFilter, newestFirst, page);
            } else if (slotIndex == 50) {
                navigate("RESOLVED", newestFirst, 0);
            } else if (slotIndex == 51) {
                navigate(statusFilter, !newestFirst, 0);
            } else if (slotIndex == 53 && page + 1 < totalPages) {
                navigate(statusFilter, newestFirst, page + 1);
            }
        }

        private void changeStatus(SqliteStore.ReportSummary report) {
            if (statusUpdatePending || !view.allowRequest().test(Action.GROUP_WRITE)) return;
            statusUpdatePending = true;
            ServerPlayer viewer = view.player();
            view.store().updateReportStatus(report.id(), viewer.getUUID(), viewer.getGameProfile().name(),
                            nextStatus(report.status()), report.status())
                    .whenComplete((updated, error) -> viewer.level().getServer().execute(() -> {
                        statusUpdatePending = false;
                        if (!view.isCurrent(this) || !view.canView() || !view.canManageStatus()) return;
                        if (error != null) {
                            view.sendError("Не удалось изменить статус репорта.");
                            return;
                        }
                        if (Boolean.TRUE.equals(updated)) {
                            playNotifySound(viewer, SoundEvents.UI_BUTTON_CLICK.value(), 0.5F, 1.2F);
                        } else {
                            view.sendError("Статус репорта уже изменён другим модератором.");
                        }
                        openPage(view, this, statusFilter, newestFirst, page);
                    }));
        }

        private void teleportToReport(SqliteStore.ReportSummary report, boolean toAuthor) {
            if (!view.allowRequest().test(Action.READ)) return;
            if (toAuthor || report.targetUuid() != null) {
                teleportToPlayer(toAuthor ? report.authorUuid() : report.targetUuid(), toAuthor);
                return;
            }
            Identifier dimension = report.dimensionId() == null ? null : Identifier.tryParse(report.dimensionId());
            ServerLevel world = findWorld(dimension);
            if (world == null) {
                view.sendError("Мир репорта недоступен.");
                return;
            }
            teleport(world, report.x(), report.y(), report.z());
        }

        private void teleportToPlayer(String playerId, boolean toAuthor) {
            String unavailable = toAuthor ? "Последнее местоположение автора репорта недоступно."
                    : "Последнее местоположение игрока недоступно.";
            UUID uuid = parsePlayerId(playerId);
            if (uuid == null) {
                view.sendError(unavailable);
                return;
            }
            if (teleportToOnlinePlayer(uuid)) return;
            MinecraftServer server = view.player().level().getServer();
            view.loadSavedPosition().apply(uuid).whenComplete((saved, error) -> server.execute(() -> {
                if (!view.isCurrent(this) || !view.canView() || !view.canTeleport()) return;
                if (teleportToOnlinePlayer(uuid)) return;
                ServerLevel world = saved == null ? null : findWorld(saved.dimension());
                if (error != null || world == null) {
                    view.sendError(unavailable);
                    return;
                }
                teleport(world, saved.x(), saved.y(), saved.z());
            }));
        }

        private static UUID parsePlayerId(String playerId) {
            if (playerId == null) return null;
            try {
                UUID uuid = UUID.fromString(playerId);
                return uuid.toString().equalsIgnoreCase(playerId) ? uuid : null;
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }

        private boolean teleportToOnlinePlayer(UUID uuid) {
            ServerPlayer destination = view.player().level().getServer().getPlayerList().getPlayer(uuid);
            if (destination == null || destination.hasDisconnected()) return false;
            teleport(destination.level(), destination.getX(), destination.getY(), destination.getZ());
            return true;
        }

        private ServerLevel findWorld(Identifier dimension) {
            return dimension == null ? null : view.player().level().getServer().getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        }

        private void teleport(ServerLevel world, double x, double y, double z) {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                view.sendError("Координаты телепортации недоступны.");
                return;
            }
            ServerPlayer viewer = view.player();
            viewer.closeContainer();
            viewer.teleportTo(world, x, y, z, Set.of(), viewer.getYRot(), viewer.getXRot(), true);
            playNotifySound(viewer, SoundEvents.ENDERMAN_TELEPORT, 0.7F, 1.0F);
        }

        private void navigate(String status, boolean newestFirst, int page) {
            playNotifySound(view.player(), SoundEvents.UI_BUTTON_CLICK.value(), 0.5F, 1.0F);
            openPage(view, this, status, newestFirst, page);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean stillValid(Player player) {
            return player == view.player() && view.isConnected() && view.canView();
        }
    }
}
