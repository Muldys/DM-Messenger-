package dmmessenger.client.ui;

import static dmmessenger.client.ui.ModText.tr;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import dmmessenger.client.ClientGroupsStore;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Group management UI sharing the messenger theme and background transparency.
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
    private MessengerScreen.ThemePalette palette;

    public GroupsScreen() {
        super(Text.literal(tr("Группы DM Messenger", "DM Messenger Groups")));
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
                this.primaryInput = new TextFieldWidget(this.textRenderer, px + 18, py + 62, PANEL_W - 36, 18, Text.literal(tr("Название", "Name")));
                this.primaryInput.setMaxLength(MAX_NAME_LEN);
                this.primaryInput.setPlaceholder(Text.literal(tr("Введите название группы...", "Enter group name...")));
                this.addDrawableChild(this.primaryInput);

                this.secondaryInput = new TextFieldWidget(this.textRenderer, px + 18, py + 132, PANEL_W - 36, 18, Text.literal(tr("Пароль", "Password")));
                this.secondaryInput.setMaxLength(32);
                this.secondaryInput.setPlaceholder(Text.literal(tr("Введите пароль...", "Enter password...")));
                this.secondaryInput.visible = this.createPrivate;
                this.addDrawableChild(this.secondaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case BROWSE -> {
                this.primaryInput = new TextFieldWidget(this.textRenderer, px + 16, py + 38, PANEL_W - 116, 18,
                        Text.literal(tr("Поиск", "Search")));
                this.primaryInput.setMaxLength(MAX_NAME_LEN);
                this.primaryInput.setPlaceholder(Text.literal(tr("Поиск по названию...", "Search by name...")));
                this.addDrawableChild(this.primaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case PASSWORD_PROMPT -> {
                this.primaryInput = new TextFieldWidget(this.textRenderer, px + 56, py + 114, PANEL_W - 112, 18, Text.literal(tr("Пароль", "Password")));
                this.primaryInput.setMaxLength(32);
                this.primaryInput.setPlaceholder(Text.literal(tr("Пароль группы...", "Group password...")));
                this.addDrawableChild(this.primaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case MANAGE -> {
                GroupDetailsPayload details = ClientGroupsStore.get().currentDetails();
                if (details != null && details.groupId() == activeManageGroupId && isSelfOwner(details)) {
                    this.primaryInput = new TextFieldWidget(this.textRenderer, px + 16, py + 58, 126, 16, Text.literal(tr("Новое имя", "New name")));
                    this.primaryInput.setMaxLength(MAX_NAME_LEN);
                    this.primaryInput.setText(details.name());
                    this.addDrawableChild(this.primaryInput);

                    this.secondaryInput = new TextFieldWidget(this.textRenderer, px + 16, py + 94, 126, 16, Text.literal(tr("Пароль", "Password")));
                    this.secondaryInput.setMaxLength(32);
                    this.secondaryInput.setPlaceholder(Text.literal(tr("Новый пароль...", "New password...")));
                    this.addDrawableChild(this.secondaryInput);
                }
            }
            default -> { }
        }
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;
        int dim = 0x70080C12;
        context.fill(0, 0, this.width, py, dim);
        context.fill(0, py + PANEL_H, this.width, this.height, dim);
        context.fill(0, py, px, py + PANEL_H, dim);
        context.fill(px + PANEL_W, py, this.width, py + PANEL_H, dim);
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        this.buttons.clear();
        this.palette = MessengerScreen.theme();

        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;

        ChatUiRenderer.drawDropShadow(ctx, px, py, PANEL_W, PANEL_H, 5);
        fillBackground(ctx, px, py, PANEL_W, PANEL_H, palette.bgDark());
        ChatUiRenderer.drawRoundedBorder(ctx, px, py, PANEL_W, PANEL_H, palette.divider());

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

        renderFields(ctx);
        renderStatusBanner(ctx, px, py);
        renderButtons(ctx, mouseX, mouseY);
        super.render(ctx, mouseX, mouseY, delta);
        if (this.view == View.BROWSE && this.pendingAdminDeleteId > 0) {
            renderAdminDeleteModal(ctx, px, py, mouseX, mouseY);
        }
    }

    private int background(int color) {
        return MessengerScreen.background(color, VoiceAudioEngine.get().messengerBackgroundTransparency());
    }

    private int secondaryText() {
        return palette.shadowText() ? palette.datePillText() : palette.muted();
    }

    private void fillBackground(DrawContext ctx, int x, int y, int w, int h, int color) {
        ChatUiRenderer.fillRoundedRect(ctx, x, y, w, h, background(color));
    }

    private void drawText(DrawContext ctx, String value, int x, int y, int color) {
        ctx.drawText(this.textRenderer, value, x, y, color, palette.shadowText());
    }

    private void drawCenteredText(DrawContext ctx, String value, int centerX, int y, int color) {
        drawText(ctx, value, centerX - this.textRenderer.getWidth(value) / 2, y, color);
    }

    private String clipText(String value, int maxWidth) {
        if (this.textRenderer.getWidth(value) <= maxWidth) return value;
        return this.textRenderer.trimToWidth(value, Math.max(8, maxWidth - 8)) + "...";
    }

    private void renderFields(DrawContext ctx) {
        for (TextFieldWidget field : new TextFieldWidget[]{this.primaryInput, this.secondaryInput}) {
            if (field == null || !field.visible) continue;
            field.setDrawsBackground(false);
            field.setEditableColor(palette.text());
            fillBackground(ctx, field.getX() - 3, field.getY() - 2,
                    field.getWidth() + 6, field.getHeight() + 4, palette.bubbleIn());
            ChatUiRenderer.drawRoundedBorder(ctx, field.getX() - 3, field.getY() - 2,
                    field.getWidth() + 6, field.getHeight() + 4,
                    field.isFocused() ? palette.accent() : palette.divider());
        }
    }

    private void renderMain(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        var store = ClientGroupsStore.get();
        List<GroupsSnapshotPayload.GroupEntry> myGroups = store.myGroups();
        int count = myGroups.size();
        int max = store.maxGroups();

        drawText(ctx, tr("Групповые чаты", "Group Chats"), px + 16, py + 11, palette.text());
        String counter = count + "/" + max;
        int cw = this.textRenderer.getWidth(counter) + 12;
        int cx = px + PANEL_W - cw - 30;
        fillBackground(ctx, cx, py + 8, cw, 14, count >= max ? 0xFF8A3440 : palette.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, cx, py + 8, cw, 14,
                count >= max ? 0xFFE05252 : palette.accent());
        drawText(ctx, counter, cx + 6, py + 11, palette.text());

        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        int listTop = py + 36;
        int listH = 160;
        if (myGroups.isEmpty()) {
            drawCenteredText(ctx,
                    tr("Вы пока не состоите ни в одной группе", "You are not in any group yet"), px + PANEL_W / 2, listTop + 62, secondaryText());
            drawCenteredText(ctx,
                    tr("Создайте новую или найдите существующую", "Create a new one or find an existing group"), px + PANEL_W / 2, listTop + 76, secondaryText());
        } else {
            int rowH = 30;
            int visible = listH / rowH;
            int maxScroll = Math.max(0, myGroups.size() - visible);
            listScroll = Math.max(0, Math.min(listScroll, maxScroll));
            for (int i = 0; i < visible && i + listScroll < myGroups.size(); i++) {
                var g = myGroups.get(i + listScroll);
                int ry = listTop + i * rowH;
                renderGroupRow(ctx, px + 14, ry, PANEL_W - 28, rowH - 4, 78, g, mouseX, mouseY);
                addBtn(px + PANEL_W - 88, ry + 4, 68, 18, tr("Управление", "Manage"), STYLE_SECONDARY, true, () -> {
                    activeManageGroupId = g.id();
                    ClientGroupsStore.get().clearStatus();
                    sendAction("GET_DETAILS", g.id(), "", "");
                    switchView(View.MANAGE);
                });
            }
        }

        boolean canCreate = count < max;
        addBtn(px + 16, py + PANEL_H - 30, 158, 20, tr("Создать группу", "Create Group"), STYLE_PRIMARY, canCreate, () -> {
            ClientGroupsStore.get().clearStatus();
            this.createPrivate = false;
            switchView(View.CREATE);
        });
        addBtn(px + 186, py + PANEL_H - 30, 158, 20, tr("Найти группу", "Find Group"), STYLE_SECONDARY, true, () -> {
            ClientGroupsStore.get().clearStatus();
            sendAction("SEARCH", 0, "", "");
            switchView(View.BROWSE);
        });
    }

    private void renderCreate(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        drawText(ctx, tr("Создание группы", "Create Group"), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        int len = this.primaryInput != null ? this.primaryInput.getText().length() : 0;
        drawText(ctx, tr("Название группы", "Group Name"), px + 18, py + 48, palette.text());
        String counter = len + "/" + MAX_NAME_LEN;
        int counterColor = len == 0 ? secondaryText() : (len >= MAX_NAME_LEN ? 0xFFF2C964 : palette.online());
        drawText(ctx, counter,
                px + PANEL_W - 18 - this.textRenderer.getWidth(counter), py + 48, counterColor);

        drawText(ctx, tr("Тип доступа", "Access Type"), px + 18, py + 90, palette.text());
        addBtn(px + 18, py + 102, 156, 18, tr("Открытая", "Open"),
                !createPrivate ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
                    createPrivate = false;
                    if (secondaryInput != null) secondaryInput.visible = false;
                });
        addBtn(px + 184, py + 102, 158, 18, tr("Закрытая (пароль)", "Private (password)"),
                createPrivate ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
                    createPrivate = true;
                    if (secondaryInput != null) secondaryInput.visible = true;
                });

        if (this.createPrivate) {
            drawText(ctx, tr("Пароль группы", "Group Password"), px + 18, py + 121, palette.text());
        }

        boolean validName = this.primaryInput != null && !this.primaryInput.getText().trim().isEmpty() && len <= MAX_NAME_LEN;
        boolean validPw = !this.createPrivate || (this.secondaryInput != null && !this.secondaryInput.getText().isBlank());
        addBtn(px + 16, py + PANEL_H - 30, 158, 20, tr("Назад", "Back"), STYLE_SECONDARY, true, () -> switchView(View.MAIN));
        addBtn(px + 186, py + PANEL_H - 30, 158, 20, tr("Создать", "Create"), STYLE_PRIMARY, validName && validPw, () -> {
            String name = this.primaryInput.getText().trim();
            String pw = this.createPrivate && this.secondaryInput != null ? this.secondaryInput.getText() : "";
            sendAction("CREATE", 0, name, pw);
        });
    }

    private void renderBrowse(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        drawText(ctx, tr("Поиск групп", "Search Groups"), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        addBtn(px + PANEL_W - 94, py + 38, 78, 18, tr("Обновить", "Refresh"), STYLE_SECONDARY, true, () -> {
            String q = primaryInput != null ? primaryInput.getText().trim() : "";
            sendAction("SEARCH", 0, q, "");
        });

        int fx = px + 14;
        int fy = py + 60;
        addBtn(fx, fy, 56, 16, tr("Все", "All"), browseFilter == BrowseFilter.ALL ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
            browseFilter = BrowseFilter.ALL;
            listScroll = 0;
        });
        addBtn(fx + 60, fy, 74, 16, tr("Открытые", "Open"), browseFilter == BrowseFilter.OPEN ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
            browseFilter = BrowseFilter.OPEN;
            listScroll = 0;
        });
        addBtn(fx + 138, fy, 74, 16, tr("Закрытые", "Closed"), browseFilter == BrowseFilter.CLOSED ? STYLE_PRIMARY : STYLE_SECONDARY, true, () -> {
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
            drawCenteredText(ctx,
                    tr("Группы не найдены", "No groups found"), px + PANEL_W / 2, listTop + 44, secondaryText());
        } else {
            int rowH = 28;
            int visible = listH / rowH;
            int maxScroll = Math.max(0, results.size() - visible);
            listScroll = Math.max(0, Math.min(listScroll, maxScroll));
            for (int i = 0; i < visible && i + listScroll < results.size(); i++) {
                var g = results.get(i + listScroll);
                int ry = listTop + i * rowH;
                renderGroupRow(ctx, px + 14, ry, PANEL_W - 28, rowH - 4,
                        canAdminDel ? 126 : 72, g, mouseX, mouseY);
                int actionRight = px + PANEL_W - 20;
                if (canAdminDel) {
                    addBtn(actionRight - 54, ry + 3, 54, 18, tr("Удалить", "Delete"), STYLE_DANGER, true, () -> {
                        pendingAdminDeleteId = g.id();
                        pendingAdminDeleteName = g.name();
                    });
                    actionRight -= 58;
                }
                if (g.isMember()) {
                    drawText(ctx, tr("Участник", "Member"), actionRight - 54, ry + 8, palette.online());
                } else {
                    boolean canJoin = ClientGroupsStore.get().myGroups().size() < ClientGroupsStore.get().maxGroups();
                    addBtn(actionRight - 62, ry + 3, 62, 18, tr("Вступить", "Join"), STYLE_PRIMARY, canJoin, () -> {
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

        addBtn(px + 16, py + PANEL_H - 30, 120, 20, tr("Назад", "Back"), STYLE_SECONDARY, true, () -> switchView(View.MAIN));
    }

    private void renderAdminDeleteModal(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        int mw = 240;
        int mh = 84;
        int mx = px + (PANEL_W - mw) / 2;
        int my = py + (PANEL_H - mh) / 2;
        ctx.fill(px + 1, py + 1, px + PANEL_W - 1, py + PANEL_H - 1, background(0xB0000000));
        ctx.fill(mx - 2, my - 2, mx + mw + 2, my + mh + 2, 0xFFE05252);
        ctx.fill(mx, my, mx + mw, my + mh, background(palette.panelBar()));
        drawCenteredText(ctx, tr("Удалить группу?", "Delete group?"), mx + mw / 2, my + 12, palette.text());
        drawCenteredText(ctx, "«" + pendingAdminDeleteName + "»", mx + mw / 2, my + 26, palette.accent());
        renderButton(ctx, new UiButton(mx + 20, my + 50, 92, 20, tr("Подтвердить", "Confirm"), STYLE_DANGER, true, () -> {}), mouseX, mouseY);
        renderButton(ctx, new UiButton(mx + mw - 112, my + 50, 92, 20, tr("Отмена", "Cancel"), STYLE_SECONDARY, true, () -> {}), mouseX, mouseY);
    }

    private void renderPasswordPrompt(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        drawText(ctx, tr("Вход в закрытую группу", "Join Private Group"), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        drawCenteredText(ctx, tr("Группа: ", "Group: ") + pendingJoinGroupName,
                px + PANEL_W / 2, py + 74, palette.accent());
        drawCenteredText(ctx, tr("Введите пароль для подключения:", "Enter password to join:"),
                px + PANEL_W / 2, py + 94, palette.text());

        boolean hasInput = this.primaryInput != null && !this.primaryInput.getText().isBlank();
        addBtn(px + 56, py + 148, 118, 20, tr("Отмена", "Cancel"), STYLE_SECONDARY, true, () -> switchView(View.BROWSE));
        addBtn(px + 186, py + 148, 118, 20, tr("Вступить", "Join"), STYLE_PRIMARY, hasInput, () ->
                sendAction("JOIN", pendingJoinGroupId, primaryInput.getText(), ""));
    }

    private void renderManage(DrawContext ctx, int px, int py, int mouseX, int mouseY) {
        GroupDetailsPayload d = ClientGroupsStore.get().currentDetails();
        if (d == null || d.groupId() != activeManageGroupId) {
            drawCenteredText(ctx, tr("Загрузка данных группы...", "Loading group data..."),
                    px + PANEL_W / 2, py + 110, secondaryText());
            addBtn(px + 16, py + PANEL_H - 30, 110, 20, tr("Назад", "Back"), STYLE_SECONDARY, true, () -> switchView(View.MAIN));
            return;
        }

        boolean isOwner = isSelfOwner(d);
        drawText(ctx, tr("Группа: ", "Group: ") + d.name(), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        String access = d.hasPassword() ? tr("Закрытая (пароль)", "Private (password)") : tr("Открытая", "Open");
        drawText(ctx,
                tr("Владелец: ", "Owner: ") + d.ownerName() + "  •  " + access, px + 16, py + 34, secondaryText());

        if (isOwner) {
            int len = this.primaryInput != null ? this.primaryInput.getText().length() : 0;
            drawText(ctx, tr("Имя (", "Name (") + len + "/16)", px + 16, py + 47, secondaryText());
            addBtn(px + 148, py + 57, 86, 18, tr("Переимен.", "Rename"), STYLE_SECONDARY,
                    this.primaryInput != null && !this.primaryInput.getText().trim().isEmpty() && len <= MAX_NAME_LEN,
                    () -> sendAction("RENAME", d.groupId(), this.primaryInput.getText().trim(), ""));

            drawText(ctx, tr("Пароль", "Password"), px + 16, py + 83, secondaryText());
            addBtn(px + 148, py + 93, 86, 18, tr("Задать", "Set"), STYLE_SECONDARY,
                    this.secondaryInput != null && !this.secondaryInput.getText().isBlank(),
                    () -> sendAction("SET_PASSWORD", d.groupId(), this.secondaryInput.getText(), ""));
            if (d.hasPassword()) {
                addBtn(px + 240, py + 93, 104, 18, tr("Удалить пароль", "Remove password"), STYLE_WARN, true,
                        () -> sendAction("SET_PASSWORD", d.groupId(), "", ""));
            }
            drawText(ctx, tr("Голосовые сообщения", "Voice messages"), px + 16, py + 119, secondaryText());
            addBtn(px + 240, py + 116, 104, 18,
                    d.voiceEnabled() ? tr("Разрешены", "Allowed") : tr("Запрещены", "Disabled"), STYLE_SECONDARY, true,
                    () -> sendAction("SET_VOICE", d.groupId(), Boolean.toString(!d.voiceEnabled()), ""));
        } else {
            drawText(ctx, tr("Голосовые: ", "Voice: ") + (d.voiceEnabled() ? tr("разрешены", "allowed") : tr("запрещены", "disabled")),
                    px + 16, py + 49, secondaryText());
        }

        int membersTop = isOwner ? py + 142 : py + 64;
        int membersH = isOwner ? 70 : 146;
        drawText(ctx, tr("Участники (", "Members (") + d.members().size() + ")",
                px + 16, membersTop, palette.text());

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
            fillBackground(ctx, px + 16, ry, PANEL_W - 32, rowH - 2, palette.panelBar());
            String prefix = memberIsOwner ? "★ " : "• ";
            drawText(ctx, prefix + m.name(), px + 22, ry + 5,
                    memberIsOwner ? 0xFFF2C964 : palette.text());

            if (isOwner && !m.uuid().equals(selfUuid)) {
                addBtn(px + PANEL_W - 142, ry + 2, 62, 14, tr("Передать", "Transfer"), STYLE_WARN, true,
                        () -> sendAction("TRANSFER", d.groupId(), m.uuid(), ""));
                addBtn(px + PANEL_W - 76, ry + 2, 56, 14, tr("Кикнуть", "Kick"), STYLE_DANGER, true,
                        () -> sendAction("KICK", d.groupId(), m.uuid(), ""));
            }
        }

        addBtn(px + 16, py + PANEL_H - 30, 100, 20, tr("Назад", "Back"), STYLE_SECONDARY, true, () -> switchView(View.MAIN));
        if (isOwner) {
            addBtn(px + PANEL_W - 146, py + PANEL_H - 30, 130, 20,
                    confirmDelete ? tr("Точно удалить?", "Confirm delete?") : tr("Удалить группу", "Delete group"), STYLE_DANGER, true, () -> {
                        if (!confirmDelete) {
                            confirmDelete = true;
                        } else {
                            sendAction("DELETE", d.groupId(), "", "");
                        }
                    });
        } else {
            addBtn(px + PANEL_W - 146, py + PANEL_H - 30, 130, 20, tr("Выйти из группы", "Leave group"), STYLE_DANGER, true,
                    () -> sendAction("LEAVE", d.groupId(), "", ""));
        }
    }

    private void renderGroupRow(
            DrawContext ctx, int x, int y, int w, int h, int reservedRight,
            GroupsSnapshotPayload.GroupEntry g, int mouseX, int mouseY) {
        boolean hovered = pendingAdminDeleteId <= 0
                && mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
        fillBackground(ctx, x, y, w, h, hovered ? palette.dialogHover() : palette.panelBar());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, w, h,
                hovered ? palette.accent() : palette.divider());

        int textX = x + 8;
        if (g.hasPassword()) {
            drawLockIcon(ctx, textX, y + (h - 8) / 2, 0xFFF2C964);
            textX += 12;
        }
        int maxTextWidth = Math.max(60, x + w - reservedRight - textX - 4);
        drawText(ctx, clipText(g.name(), maxTextWidth), textX, y + 4, palette.text());
        String meta = tr("Участников: ", "Members: ") + g.memberCount() + "  •  Владелец: " + g.ownerName();
        drawText(ctx, clipText(meta, maxTextWidth), textX, y + 14, secondaryText());
    }

    private void drawLockIcon(DrawContext ctx, int x, int y, int color) {
        ctx.fill(x + 2, y, x + 6, y + 1, color);
        ctx.fill(x + 1, y + 1, x + 2, y + 4, color);
        ctx.fill(x + 6, y + 1, x + 7, y + 4, color);
        ctx.fill(x, y + 4, x + 8, y + 9, color);
        ctx.fill(x + 3, y + 5, x + 5, y + 7, palette.panelBar());
    }

    private void renderStatusBanner(DrawContext ctx, int px, int py) {
        String msg = ClientGroupsStore.get().statusMessage();
        if (msg == null || msg.isEmpty()) return;
        boolean err = ClientGroupsStore.get().statusError();
        int bw = Math.min(PANEL_W - 24, this.textRenderer.getWidth(msg) + 16);
        int bx = px + (PANEL_W - bw) / 2;
        int by = py + PANEL_H + 6;
        fillBackground(ctx, bx, by, bw, 16, err ? 0xFF8A3440 : palette.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, bx, by, bw, 16, err ? 0xFFE55B5B : palette.online());
        drawCenteredText(ctx, msg, px + PANEL_W / 2, by + 4, palette.text());
    }

    private void renderButtons(DrawContext ctx, int mouseX, int mouseY) {
        for (UiButton btn : this.buttons) {
            renderButton(ctx, btn, pendingAdminDeleteId > 0 ? -1 : mouseX,
                    pendingAdminDeleteId > 0 ? -1 : mouseY);
        }
    }

    private void renderButton(DrawContext ctx, UiButton btn, int mouseX, int mouseY) {
        boolean hovered = btn.contains(mouseX, mouseY);
        int fill;
        int border;
        int text;
        if (!btn.enabled()) {
            fill = palette.buttonIdle();
            border = palette.divider();
            text = secondaryText();
        } else {
            switch (btn.style()) {
                case STYLE_PRIMARY -> {
                    fill = hovered ? palette.read() : palette.accent();
                    border = hovered ? palette.read() : palette.accent();
                    text = palette.shadowText() ? 0xFF101820 : palette.activeText();
                }
                case STYLE_DANGER -> {
                    fill = hovered ? 0xFFB84658 : 0xFF9C3444;
                    border = 0xFFE05260;
                    text = 0xFFFFFFFF;
                }
                case STYLE_WARN -> {
                    fill = hovered ? 0xFF805514 : 0xFF9A6A1F;
                    border = 0xFFD2A451;
                    text = 0xFFFFFFFF;
                }
                default -> {
                    fill = hovered ? palette.dialogHover() : palette.buttonIdle();
                    border = hovered ? palette.accent() : palette.divider();
                    text = palette.text();
                }
            }
        }
        fillBackground(ctx, btn.x(), btn.y(), btn.w(), btn.h(), fill);
        ChatUiRenderer.drawRoundedBorder(ctx, btn.x(), btn.y(), btn.w(), btn.h(), border);
        int ty = btn.y() + (btn.h() - this.textRenderer.fontHeight) / 2 + 1;
        drawCenteredText(ctx, btn.label(), btn.x() + btn.w() / 2, ty, text);
    }

    private void addBtn(int x, int y, int w, int h, String label, int style, boolean enabled, Runnable action) {
        this.buttons.add(new UiButton(x, y, w, h, label, style, enabled, action));
    }

    private void playClick() {
        if (this.client != null) {
            this.client.getSoundManager().play(
                    PositionedSoundInstance.master(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.view == View.BROWSE && this.pendingAdminDeleteId > 0) {
            if (button == 0) {
                int mx = (this.width - 240) / 2;
                int my = (this.height - 84) / 2;
                if (mouseX >= mx + 20 && mouseX <= mx + 112 && mouseY >= my + 50 && mouseY <= my + 70) {
                    playClick();
                    String q = primaryInput != null ? primaryInput.getText().trim() : "";
                    sendAction("ADMIN_DELETE", pendingAdminDeleteId, q, "");
                    pendingAdminDeleteId = -1;
                    pendingAdminDeleteName = "";
                } else if (mouseX >= mx + 128 && mouseX <= mx + 220 && mouseY >= my + 50 && mouseY <= my + 70) {
                    playClick();
                    pendingAdminDeleteId = -1;
                    pendingAdminDeleteName = "";
                }
            }
            return true;
        }
        if (button == 0) {
            for (UiButton btn : this.buttons) {
                if (btn.contains(mouseX, mouseY)) {
                    playClick();
                    btn.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        return this.pendingAdminDeleteId > 0 || super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return this.pendingAdminDeleteId > 0 || super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (this.pendingAdminDeleteId > 0) return true;
        if (verticalAmount != 0) {
            listScroll = Math.max(0, listScroll - (int) Math.signum(verticalAmount));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (this.pendingAdminDeleteId > 0) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                pendingAdminDeleteId = -1;
                pendingAdminDeleteName = "";
            }
            return true;
        }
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
    public boolean charTyped(char chr, int modifiers) {
        return this.pendingAdminDeleteId > 0 || super.charTyped(chr, modifiers);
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
