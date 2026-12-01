package dmmessenger.client.ui;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import dmmessenger.client.ClientGroupsStore;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Unified dark-graphite UI for creating, browsing, joining, and managing chat groups.
 */
public final class GroupsScreen extends Screen {
    private static final int PANEL_W = 360;
    private static final int PANEL_H = 248;
    private static final int MAX_NAME_LEN = 16;

    public enum View {
        MAIN, CREATE, BROWSE, PASSWORD_PROMPT, MANAGE
    }

    private record UiButton(int x, int y, int w, int h, String label, int style, boolean enabled, Runnable action) {
        boolean contains(double mx, double my) {
            return enabled && mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private static final int STYLE_PRIMARY = 1;
    private static final int STYLE_SECONDARY = 2;
    private static final int STYLE_DANGER = 3;
    private static final int STYLE_WARN = 4;

    private View view = View.MAIN;
    private boolean createPrivate;
    private long pendingJoinGroupId;
    private String pendingJoinGroupName = "";
    private long activeManageGroupId;
    private boolean confirmDelete;
    private enum BrowseFilter { ALL, OPEN, CLOSED }
    private BrowseFilter browseFilter = BrowseFilter.ALL;
    private long pendingAdminDeleteId = -1;
    private String pendingAdminDeleteName = "";
    private int listScroll;

    private TextFieldWidget primaryInput;
    private TextFieldWidget secondaryInput;
    private final List<UiButton> buttons = new ArrayList<>();

    public GroupsScreen() {
        super(Text.literal("Группы DM Messenger"));
    }

    public void onServerUpdated() {
        if (this.view == View.CREATE && !ClientGroupsStore.get().statusError()
                && !ClientGroupsStore.get().statusMessage().isEmpty()) {
            switchView(View.MAIN);
            return;
        }
        if (this.view == View.PASSWORD_PROMPT && !ClientGroupsStore.get().statusError()
                && !ClientGroupsStore.get().statusMessage().isEmpty()) {
            switchView(View.BROWSE);
            return;
        }
        if (this.view == View.MANAGE && ClientGroupsStore.get().myGroups().stream()
                .noneMatch(g -> g.id() == activeManageGroupId)) {
            switchView(View.MAIN);
        }
    }

    public void onDetailsUpdated(GroupDetailsPayload details) {
        if (details != null && details.groupId() == activeManageGroupId && view == View.MANAGE) {
            rebuildWidgetsForView();
        }
    }

    @Override
    protected void init() {
        super.init();
        if (ClientPlayNetworking.canSend(GroupActionPayload.ID)) {
            ClientPlayNetworking.send(new GroupActionPayload("LIST_MY", 0, "", ""));
        }
        rebuildWidgetsForView();
    }

    private void switchView(View next) {
        this.view = next;
        this.listScroll = 0;
        this.confirmDelete = false;
        this.pendingAdminDeleteId = -1;
        this.pendingAdminDeleteName = "";
        rebuildWidgetsForView();
    }

    private void rebuildWidgetsForView() {
        this.clearChildren();
        this.primaryInput = null;
        this.secondaryInput = null;

        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;

        switch (this.view) {
            case CREATE -> {
                this.primaryInput = new TextFieldWidget(this.textRenderer, px + 18, py + 62, PANEL_W - 36, 18, Text.literal("Название"));
                this.primaryInput.setMaxLength(MAX_NAME_LEN);
                this.primaryInput.setPlaceholder(Text.literal("Введите название группы..."));
                this.addDrawableChild(this.primaryInput);

                this.secondaryInput = new TextFieldWidget(this.textRenderer, px + 18, py + 132, PANEL_W - 36, 18, Text.literal("Пароль"));
                this.secondaryInput.setMaxLength(32);
                this.secondaryInput.setPlaceholder(Text.literal("Введите пароль..."));
                this.secondaryInput.visible = this.createPrivate;
                this.addDrawableChild(this.secondaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case BROWSE -> {
                this.primaryInput = new TextFieldWidget(this.textRenderer, px + 16, py + 38, PANEL_W - 116, 18, Text.literal("Поиск"));
                this.primaryInput.setMaxLength(MAX_NAME_LEN);
                this.primaryInput.setPlaceholder(Text.literal("Поиск по названию..."));
                this.addDrawableChild(this.primaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case PASSWORD_PROMPT -> {
                this.primaryInput = new TextFieldWidget(this.textRenderer, px + 56, py + 114, PANEL_W - 112, 18, Text.literal("Пароль"));
                this.primaryInput.setMaxLength(32);
                this.primaryInput.setPlaceholder(Text.literal("Пароль группы..."));
                this.addDrawableChild(this.primaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case MANAGE -> {
                GroupDetailsPayload details = ClientGroupsStore.get().currentDetails();
                if (details != null && details.groupId() == activeManageGroupId && isSelfOwner(details)) {
                    this.primaryInput = new TextFieldWidget(this.textRenderer, px + 16, py + 58, 126, 16, Text.literal("Новое имя"));
                    this.primaryInput.setMaxLength(MAX_NAME_LEN);
                    this.primaryInput.setText(details.name());
                    this.addDrawableChild(this.primaryInput);

                    this.secondaryInput = new TextFieldWidget(this.textRenderer, px + 16, py + 94, 126, 16, Text.literal("Пароль"));
                    this.secondaryInput.setMaxLength(32);
                    this.secondaryInput.setPlaceholder(Text.literal("Новый пароль..."));
                    this.addDrawableChild(this.secondaryInput);
                }
            }
            default -> { }
        }
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, this.width, this.height, 0x700D0E12);
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        this.buttons.clear();

        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;

        ChatUiRenderer.drawDropShadow(ctx, px, py, PANEL_W, PANEL_H, 5);
        ChatUiRenderer.fillRoundedGradient(ctx, px, py, PANEL_W, PANEL_H, 0xF51D1F25, 0xF515171C);
        ctx.fill(px + 2, py + 1, px + PANEL_W - 2, py + 2, 0x1EFFFFFF);
        ChatUiRenderer.drawRoundedBorder(ctx, px, py, PANEL_W, PANEL_H, 0xFF393C47);

        // Close button top-right
        int closeX = px + PANEL_W - 22;
        int closeY = py + 8;
        addBtn(closeX, closeY, 14, 14, "×", STYLE_SECONDARY, true, this::close);

        switch (this.view) {
            case MAIN -> renderMain(ctx, px, py, mouseX, mouseY);
            case CREATE -> renderCreate(ctx, px, py, mouseX, mouseY);
            case BROWSE -> renderBrowse(ctx, px, py, mouseX, mouseY);
            case PASSWORD_PROMPT -> renderPasswordPrompt(ctx, px, py, mouseX, mouseY);
            case MANAGE -> renderManage(ctx, px, py, mouseX, mouseY);
        }

        renderStatusBanner(ctx, px, py);
        renderButtons(ctx, mouseX, mouseY);
        super.render(ctx, mouseX, mouseY, delta);
    }

    private void renderMain(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        var store = ClientGroupsStore.get();
        List<GroupsSnapshotPayload.GroupEntry> myGroups = store.myGroups();
        int count = myGroups.size();
        int max = store.maxGroups();

        ctx.drawTextWithShadow(this.textRenderer, "Групповые чаты", px + 16, py + 11, 0xFFFFFFFF);
        String counter = count + "/" + max;
        int cw = this.textRenderer.getWidth(counter) + 12;
        int cx = px + PANEL_W - cw - 30;
        ChatUiRenderer.fillRoundedRect(ctx, cx, py + 8, cw, 14, count >= max ? 0x996B2929 : 0x99263859);
        ChatUiRenderer.drawRoundedBorder(ctx, cx, py + 8, cw, 14, count >= max ? 0xFFE55B5B : 0xFF4F82E8);
        ctx.drawTextWithShadow(this.textRenderer, counter, cx + 6, py + 11, 0xFFFFFFFF);

        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, 0xFF2E313A);

        int listTop = py + 36;
        int listH = 160;
        if (myGroups.isEmpty()) {
            ctx.drawCenteredTextWithShadow(this.textRenderer,
                    "Вы пока не состоите ни в одной группе", px + PANEL_W / 2, listTop + 62, 0xFF8C92A3);
            ctx.drawCenteredTextWithShadow(this.textRenderer,
                    "Создайте новую или найдите существующую", px + PANEL_W / 2, listTop + 76, 0xFF6B7080);
        } else {
            int rowH = 30;
            int visible = listH / rowH;
            int maxScroll = Math.max(0, myGroups.size() - visible);
            listScroll = Math.max(0, Math.min(listScroll, maxScroll));
            for (int i = 0; i < visible && i + listScroll < myGroups.size(); i++) {
                var g = myGroups.get(i + listScroll);
                int ry = listTop + i * rowH;
                renderGroupRow(ctx, px + 14, ry, PANEL_W - 28, rowH - 4, g, mouseX, mouseY);
                addBtn(px + PANEL_W - 88, ry + 4, 68, 18, "Управление", STYLE_SECONDARY, true, () -> {
                    activeManageGroupId = g.id();
                    ClientGroupsStore.get().clearStatus();
                    sendAction("GET_DETAILS", g.id(), "", "");
                    switchView(View.MANAGE);
                });
            }
        }

        boolean canCreate = count < max;
        addBtn(px + 16, py + PANEL_H - 30, 158, 20, "Создать группу", STYLE_PRIMARY, canCreate, () -> {
            ClientGroupsStore.get().clearStatus();
            this.createPrivate = false;
            switchView(View.CREATE);
        });
        addBtn(px + 186, py + PANEL_H - 30, 158, 20, "Найти группу", STYLE_SECONDARY, true, () -> {
            ClientGroupsStore.get().clearStatus();
            sendAction("SEARCH", 0, "", "");
            switchView(View.BROWSE);
        });
    }

    private void renderCreate(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        ctx.drawTextWithShadow(this.textRenderer, "Создание группы", px + 16, py + 11, 0xFFFFFFFF);
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, 0xFF2E313A);

        int len = this.primaryInput != null ? this.primaryInput.getText().length() : 0;
        ctx.drawTextWithShadow(this.textRenderer, "Название группы", px + 18, py + 48, 0xFFD0D4DC);
        String counter = len + "/" + MAX_NAME_LEN;
        int counterColor = len == 0 ? 0xFF8C92A3 : (len >= MAX_NAME_LEN ? 0xFFF2C964 : 0xFF6FCF97);
        ctx.drawTextWithShadow(this.textRenderer, counter,
                px + PANEL_W - 18 - this.textRenderer.getWidth(counter), py + 48, counterColor);

        ctx.drawTextWithShadow(this.textRenderer, "Тип доступа", px + 18, py + 90, 0xFFD0D4DC);
        addBtn(px + 18, py + 102, 156, 18, "Открытая",
                !createPrivate ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
                    createPrivate = false;
                    if (secondaryInput != null) secondaryInput.visible = false;
                });
        addBtn(px + 184, py + 102, 158, 18, "Закрытая (пароль)",
                createPrivate ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
                    createPrivate = true;
                    if (secondaryInput != null) secondaryInput.visible = true;
                });

        if (this.createPrivate) {
            ctx.drawTextWithShadow(this.textRenderer, "Пароль группы", px + 18, py + 121, 0xFFD0D4DC);
        }

        boolean validName = this.primaryInput != null && !this.primaryInput.getText().trim().isEmpty() && len <= MAX_NAME_LEN;
        boolean validPw = !this.createPrivate || (this.secondaryInput != null && !this.secondaryInput.getText().isBlank());
        addBtn(px + 16, py + PANEL_H - 30, 158, 20, "Назад", STYLE_SECONDARY, true, () -> switchView(View.MAIN));
        addBtn(px + 186, py + PANEL_H - 30, 158, 20, "Создать", STYLE_PRIMARY, validName && validPw, () -> {
            String name = this.primaryInput.getText().trim();
            String pw = this.createPrivate && this.secondaryInput != null ? this.secondaryInput.getText() : "";
            sendAction("CREATE", 0, name, pw);
        });
    }

    private void renderBrowse(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        ctx.drawTextWithShadow(this.textRenderer, "Поиск групп", px + 16, py + 11, 0xFFFFFFFF);
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, 0xFF2E313A);

        addBtn(px + PANEL_W - 94, py + 38, 78, 18, "Обновить", STYLE_SECONDARY, true, () -> {
            String q = primaryInput != null ? primaryInput.getText().trim() : "";
            sendAction("SEARCH", 0, q, "");
        });

        int fx = px + 14;
        int fy = py + 60;
        addBtn(fx, fy, 56, 16, "Все", browseFilter == BrowseFilter.ALL ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
            browseFilter = BrowseFilter.ALL;
            listScroll = 0;
        });
        addBtn(fx + 60, fy, 74, 16, "Открытые", browseFilter == BrowseFilter.OPEN ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
            browseFilter = BrowseFilter.OPEN;
            listScroll = 0;
        });
        addBtn(fx + 138, fy, 74, 16, "Закрытые", browseFilter == BrowseFilter.CLOSED ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
            browseFilter = BrowseFilter.CLOSED;
            listScroll = 0;
        });

        List<GroupsSnapshotPayload.GroupEntry> results = ClientGroupsStore.get().searchResults().stream()
                .filter(g -> switch (browseFilter) {
                    case ALL -> true;
                    case OPEN -> !g.hasPassword();
                    case CLOSED -> g.hasPassword();
                })
                .toList();
        boolean canAdminDel = ClientGroupsStore.get().canAdminDelete();
        int listTop = py + 82;
        int listH = 112;
        if (results.isEmpty()) {
            ctx.drawCenteredTextWithShadow(this.textRenderer,
                    "Группы не найдены", px + PANEL_W / 2, listTop + 44, 0xFF8C92A3);
        } else {
            int rowH = 28;
            int visible = listH / rowH;
            int maxScroll = Math.max(0, results.size() - visible);
            listScroll = Math.max(0, Math.min(listScroll, maxScroll));
            for (int i = 0; i < visible && i + listScroll < results.size(); i++) {
                var g = results.get(i + listScroll);
                int ry = listTop + i * rowH;
                renderGroupRow(ctx, px + 14, ry, PANEL_W - 28, rowH - 4, g, mouseX, mouseY);
                int actionRight = px + PANEL_W - 20;
                if (canAdminDel) {
                    addBtn(actionRight - 54, ry + 3, 54, 18, "Удалить", STYLE_DANGER, true, () -> {
                        pendingAdminDeleteId = g.id();
                        pendingAdminDeleteName = g.name();
                    });
                    actionRight -= 58;
                }
                if (g.isMember()) {
                    ctx.drawTextWithShadow(this.textRenderer, "Участник", actionRight - 54, ry + 8, 0xFF6FCF97);
                } else {
                    boolean canJoin = ClientGroupsStore.get().myGroups().size() < ClientGroupsStore.get().maxGroups();
                    addBtn(actionRight - 62, ry + 3, 62, 18, "Вступить", STYLE_PRIMARY, canJoin, () -> {
                        ClientGroupsStore.get().clearStatus();
                        if (g.hasPassword()) {
                            pendingJoinGroupId = g.id();
                            pendingJoinGroupName = g.name();
                            switchView(View.PASSWORD_PROMPT);
                        } else {
                            sendAction("JOIN", g.id(), "", "");
                        }
                    });
                }
            }
        }

        if (pendingAdminDeleteId > 0) {
            int mw = 240;
            int mh = 84;
            int mx = px + (PANEL_W - mw) / 2;
            int my = py + (PANEL_H - mh) / 2;
            ctx.fill(mx - 2, my - 2, mx + mw + 2, my + mh + 2, 0xFFE05252);
            ctx.fill(mx, my, mx + mw, my + mh, 0xFF1A1D24);
            ctx.drawCenteredTextWithShadow(this.textRenderer, "Удалить группу?", mx + mw / 2, my + 12, 0xFFFFFFFF);
            ctx.drawCenteredTextWithShadow(this.textRenderer, "«" + pendingAdminDeleteName + "»", mx + mw / 2, my + 26, 0xFF5FA3FF);
            addBtn(mx + 20, my + 50, 92, 20, "Подтвердить", STYLE_DANGER, true, () -> {
                String q = primaryInput != null ? primaryInput.getText().trim() : "";
                sendAction("ADMIN_DELETE", pendingAdminDeleteId, q, "");
                pendingAdminDeleteId = -1;
                pendingAdminDeleteName = "";
            });
            addBtn(mx + mw - 112, my + 50, 92, 20, "Отмена", STYLE_SECONDARY, true, () -> {
                pendingAdminDeleteId = -1;
                pendingAdminDeleteName = "";
            });
        }

        addBtn(px + 16, py + PANEL_H - 30, 120, 20, "Назад", STYLE_SECONDARY, true, () -> switchView(View.MAIN));
    }

    private void renderPasswordPrompt(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        ctx.drawTextWithShadow(this.textRenderer, "Вход в закрытую группу", px + 16, py + 11, 0xFFFFFFFF);
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, 0xFF2E313A);

        ctx.drawCenteredTextWithShadow(this.textRenderer, "Группа: " + pendingJoinGroupName,
                px + PANEL_W / 2, py + 74, 0xFF5FA3FF);
        ctx.drawCenteredTextWithShadow(this.textRenderer, "Введите пароль для подключения:",
                px + PANEL_W / 2, py + 94, 0xFFD0D4DC);

        boolean hasInput = this.primaryInput != null && !this.primaryInput.getText().isBlank();
        addBtn(px + 56, py + 148, 118, 20, "Отмена", STYLE_SECONDARY, true, () -> switchView(View.BROWSE));
        addBtn(px + 186, py + 148, 118, 20, "Вступить", STYLE_PRIMARY, hasInput, () ->
                sendAction("JOIN", pendingJoinGroupId, primaryInput.getText(), ""));
    }

    private void renderManage(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        GroupDetailsPayload d = ClientGroupsStore.get().currentDetails();
        if (d == null || d.groupId() != activeManageGroupId) {
            ctx.drawCenteredTextWithShadow(this.textRenderer, "Загрузка данных группы...",
                    px + PANEL_W / 2, py + 110, 0xFF8C92A3);
            addBtn(px + 16, py + PANEL_H - 30, 110, 20, "Назад", STYLE_SECONDARY, true, () -> switchView(View.MAIN));
            return;
        }

        boolean isOwner = isSelfOwner(d);
        ctx.drawTextWithShadow(this.textRenderer, "Группа: " + d.name(), px + 16, py + 11, 0xFFFFFFFF);
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, 0xFF2E313A);

        String access = d.hasPassword() ? "Закрытая (пароль)" : "Открытая";
        ctx.drawTextWithShadow(this.textRenderer,
                "Владелец: " + d.ownerName() + "  •  " + access, px + 16, py + 34, 0xFFA8B0C2);

        if (isOwner) {
            int len = this.primaryInput != null ? this.primaryInput.getText().length() : 0;
            ctx.drawTextWithShadow(this.textRenderer, "Имя (" + len + "/16)", px + 16, py + 47, 0xFF8C92A3);
            addBtn(px + 148, py + 57, 86, 18, "Переимен.", STYLE_SECONDARY,
                    this.primaryInput != null && !this.primaryInput.getText().trim().isEmpty() && len <= MAX_NAME_LEN,
                    () -> sendAction("RENAME", d.groupId(), this.primaryInput.getText().trim(), ""));

            ctx.drawTextWithShadow(this.textRenderer, "Пароль", px + 16, py + 83, 0xFF8C92A3);
            addBtn(px + 148, py + 93, 86, 18, "Задать", STYLE_SECONDARY,
                    this.secondaryInput != null && !this.secondaryInput.getText().isBlank(),
                    () -> sendAction("SET_PASSWORD", d.groupId(), this.secondaryInput.getText(), ""));
            if (d.hasPassword()) {
                addBtn(px + 240, py + 93, 104, 18, "Удалить пароль", STYLE_WARN, true,
                        () -> sendAction("SET_PASSWORD", d.groupId(), "", ""));
            }
        }

        int membersTop = isOwner ? py + 120 : py + 52;
        int membersH = isOwner ? 92 : 158;
        ctx.drawTextWithShadow(this.textRenderer, "Участники (" + d.members().size() + ")",
                px + 16, membersTop, 0xFFD0D4DC);

        int listTop = membersTop + 12;
        int rowH = 20;
        int visible = Math.max(1, (membersH - 12) / rowH);
        int maxScroll = Math.max(0, d.members().size() - visible);
        listScroll = Math.max(0, Math.min(listScroll, maxScroll));

        String selfUuid = this.client != null && this.client.player != null
                ? this.client.player.getUuidAsString() : "";

        for (int i = 0; i < visible && i + listScroll < d.members().size(); i++) {
            var m = d.members().get(i + listScroll);
            int ry = listTop + i * rowH;
            boolean memberIsOwner = m.uuid().equals(d.ownerUuid());
            ChatUiRenderer.fillRoundedRect(ctx, px + 16, ry, PANEL_W - 32, rowH - 2, 0xCC23262E);
            String prefix = memberIsOwner ? "★ " : "• ";
            ctx.drawTextWithShadow(this.textRenderer, prefix + m.name(), px + 22, ry + 5,
                    memberIsOwner ? 0xFFF2C964 : 0xFFEAECEF);

            if (isOwner && !m.uuid().equals(selfUuid)) {
                addBtn(px + PANEL_W - 142, ry + 2, 62, 14, "Передать", STYLE_WARN, true,
                        () -> sendAction("TRANSFER", d.groupId(), m.uuid(), ""));
                addBtn(px + PANEL_W - 76, ry + 2, 56, 14, "Кикнуть", STYLE_DANGER, true,
                        () -> sendAction("KICK", d.groupId(), m.uuid(), ""));
            }
        }

        addBtn(px + 16, py + PANEL_H - 30, 100, 20, "Назад", STYLE_SECONDARY, true, () -> switchView(View.MAIN));
        if (isOwner) {
            addBtn(px + PANEL_W - 146, py + PANEL_H - 30, 130, 20,
                    confirmDelete ? "Точно удалить?" : "Удалить группу", STYLE_DANGER, true, () -> {
                        if (!confirmDelete) {
                            confirmDelete = true;
                        } else {
                            sendAction("DELETE", d.groupId(), "", "");
                        }
                    });
        } else {
            addBtn(px + PANEL_W - 146, py + PANEL_H - 30, 130, 20, "Выйти из группы", STYLE_DANGER, true,
                    () -> sendAction("LEAVE", d.groupId(), "", ""));
        }
    }

    private void renderGroupRow(
            DrawContext ctx, int x, int y, int w, int h,
            GroupsSnapshotPayload.GroupEntry g, int mouseX, int mouseY) {
        boolean hovered = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
        ChatUiRenderer.fillRoundedGradient(ctx, x, y, w, h,
                hovered ? 0xEE2B2E38 : 0xCC22242C,
                hovered ? 0xEE23262E : 0xCC1C1E25);
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, w, h, hovered ? 0xFF4F5464 : 0xFF30333D);

        int textX = x + 8;
        if (g.hasPassword()) {
            drawLockIcon(ctx, textX, y + (h - 8) / 2, 0xFFF2C964);
            textX += 12;
        }
        ctx.drawTextWithShadow(this.textRenderer, g.name(), textX, y + 4, 0xFFFFFFFF);
        String meta = "Участников: " + g.memberCount() + "  •  Владелец: " + g.ownerName();
        ctx.drawTextWithShadow(this.textRenderer, meta, textX, y + 14, 0xFF8C92A3);
    }

    private static void drawLockIcon(DrawContext ctx, int x, int y, int color) {
        ctx.fill(x + 2, y, x + 6, y + 1, color);
        ctx.fill(x + 1, y + 1, x + 2, y + 4, color);
        ctx.fill(x + 6, y + 1, x + 7, y + 4, color);
        ctx.fill(x, y + 4, x + 8, y + 9, color);
        ctx.fill(x + 3, y + 5, x + 5, y + 7, 0xFF1C1E25);
    }

    private void renderStatusBanner(DrawContext ctx, int px, int py) {
        String msg = ClientGroupsStore.get().statusMessage();
        if (msg == null || msg.isEmpty()) return;
        boolean err = ClientGroupsStore.get().statusError();
        int bw = Math.min(PANEL_W - 24, this.textRenderer.getWidth(msg) + 16);
        int bx = px + (PANEL_W - bw) / 2;
        int by = py + PANEL_H + 6;
        ChatUiRenderer.fillRoundedRect(ctx, bx, by, bw, 16, err ? 0xEE5C2121 : 0xEE1F4E35);
        ChatUiRenderer.drawRoundedBorder(ctx, bx, by, bw, 16, err ? 0xFFE55B5B : 0xFF6FCF97);
        ctx.drawCenteredTextWithShadow(this.textRenderer, msg, px + PANEL_W / 2, by + 4, 0xFFFFFFFF);
    }

    private void renderButtons(DrawContext ctx, int mouseX, int mouseY) {
        for (UiButton btn : this.buttons) {
            boolean hovered = btn.contains(mouseX, mouseY);
            int top, bot, border, text;
            if (!btn.enabled()) {
                top = 0xAA1C1E24;
                bot = 0xAA181A1F;
                border = 0xFF2B2E36;
                text = 0xFF676C7A;
            } else {
                switch (btn.style()) {
                    case STYLE_PRIMARY -> {
                        top = hovered ? 0xF25288F0 : 0xEB4278E2;
                        bot = hovered ? 0xF2386AD0 : 0xEB2D5EC0;
                        border = 0xFF6B9EFF;
                        text = 0xFFFFFFFF;
                    }
                    case STYLE_DANGER -> {
                        top = hovered ? 0xF2D44B4B : 0xEBAC3535;
                        bot = hovered ? 0xF2A83333 : 0xEB872626;
                        border = 0xFFE56B6B;
                        text = 0xFFFFFFFF;
                    }
                    case STYLE_WARN -> {
                        top = hovered ? 0xF2C28F38 : 0xEB9C7128;
                        bot = hovered ? 0xF29E7024 : 0xEB7D591D;
                        border = 0xFFE6B84C;
                        text = 0xFFFFFFFF;
                    }
                    default -> {
                        top = hovered ? 0xEE353844 : 0xDC272A33;
                        bot = hovered ? 0xEE292B35 : 0xDC1E2027;
                        border = hovered ? 0xFF5D6375 : 0xFF3E424E;
                        text = hovered ? 0xFFFFFFFF : 0xFFD8DEE9;
                    }
                }
            }
            ChatUiRenderer.fillRoundedGradient(ctx, btn.x(), btn.y(), btn.w(), btn.h(), top, bot);
            ChatUiRenderer.drawRoundedBorder(ctx, btn.x(), btn.y(), btn.w(), btn.h(), border);
            int ty = btn.y() + (btn.h() - this.textRenderer.fontHeight) / 2 + 1;
            ctx.drawCenteredTextWithShadow(this.textRenderer, btn.label(), btn.x() + btn.w() / 2, ty, text);
        }
    }

    private void addBtn(int x, int y, int w, int h, String label, int style, boolean enabled, Runnable action) {
        this.buttons.add(new UiButton(x, y, w, h, label, style, enabled, action));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            for (UiButton btn : this.buttons) {
                if (btn.contains(mouseX, mouseY)) {
                    if (this.client != null) {
                        this.client.getSoundManager().play(
                                PositionedSoundInstance.master(SoundEvents.UI_BUTTON_CLICK, 1.0F));
                    }
                    btn.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount != 0) {
            listScroll = Math.max(0, listScroll - (int) Math.signum(verticalAmount));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && this.view != View.MAIN) {
            switchView(this.view == View.PASSWORD_PROMPT ? View.BROWSE : View.MAIN);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER && this.view == View.BROWSE && this.primaryInput != null) {
            sendAction("SEARCH", 0, this.primaryInput.getText().trim(), "");
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private boolean isSelfOwner(GroupDetailsPayload d) {
        if (this.client == null || this.client.player == null) return false;
        UUID self = this.client.player.getUuid();
        return d.ownerUuid().equals(self.toString());
    }

    private static void sendAction(String action, long groupId, String arg1, String arg2) {
        if (ClientPlayNetworking.canSend(GroupActionPayload.ID)) {
            ClientPlayNetworking.send(new GroupActionPayload(action, groupId, arg1, arg2));
        }
    }
}
