package dmmessenger.client.ui;

import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.KeyEvent;
import static dmmessenger.client.ui.ModText.tr;

import dmmessenger.client.network.ClientTransport;
import com.mojang.blaze3d.platform.InputConstants;
import dmmessenger.client.ClientGroupsStore;
import dmmessenger.client.ClientCallStore;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupDetailsPayload.MemberEntry;
import dmmessenger.network.GroupsSnapshotPayload;
import dmmessenger.network.GroupsSnapshotPayload.GroupEntry;
import dmmessenger.protocol.CallMessages.Participant;
import dmmessenger.groups.GroupAppearance;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

/**
 * Group management UI sharing the messenger theme and background transparency.
 */
public final class GroupsScreen extends Screen {
    private static final int PANEL_W = 360;
    private static final int PANEL_H = 248;
    private static final int MAX_NAME_LEN = dmmessenger.groups.GroupNames.MAX_NAME_LENGTH;
    private static final int CLOSE_RIGHT = 27;
    private static final int CLOSE_TOP = 9;

    public enum View {
        MAIN, CREATE, BROWSE, PASSWORD_PROMPT, MANAGE, MEMBER_ACTIONS
    }

    private record UiButton(int x, int y, int w, int h, String label, int style, boolean enabled, Runnable action) {
        boolean contains(double mx, double my) {
            return enabled && mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private static final int STYLE_SELECTED = 1;
    private static final int STYLE_SECONDARY = 2;
    private static final int STYLE_DANGER = 3;
    private static final int STYLE_WARN = 4;

    private View view = View.MAIN;
    private boolean createPrivate;
    private long pendingJoinGroupId;
    private String pendingJoinGroupName = "";
    private long activeManageGroupId;
    private String selectedMemberUuid = "";
    private boolean confirmDelete;
    private enum BrowseFilter { ALL, OPEN, CLOSED }
    private BrowseFilter browseFilter = BrowseFilter.ALL;
    private long pendingAdminDeleteId = -1;
    private String pendingAdminDeleteName = "";
    private int listScroll;

    private EditBox primaryInput;
    private EditBox secondaryInput;
    private final EmojiPicker emojiPicker = new EmojiPicker();
    private final TextColorPicker textColorPicker = new TextColorPicker();
    private boolean emojiPickerOpen;
    private final List<UiButton> buttons = new ArrayList<>();
    private MessengerScreen.ThemePalette palette;

    public GroupsScreen() {
        super(Component.literal(tr("Группы DM Messenger", "DM Messenger Groups")));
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
        if (isGroupManagementView() && ClientGroupsStore.get().myGroups().stream()
                .noneMatch(g -> g.id() == activeManageGroupId)) {
            switchView(View.MAIN);
        }
    }

    public void onDetailsUpdated(GroupDetailsPayload details) {
        if (details != null && details.groupId() == activeManageGroupId && isGroupManagementView()) {
            if (view == View.MEMBER_ACTIONS && details.members().stream().noneMatch(
                            member -> member.uuid().equals(selectedMemberUuid) && canManageMember(details, member))) {
                switchView(View.MANAGE);
                return;
            }
            rebuildWidgetsForView();
        }
    }

    private boolean isGroupManagementView() {
        return view == View.MANAGE || view == View.MEMBER_ACTIONS;
    }

    @Override
    protected void init() {
        super.init();
        if (ClientTransport.canSend(GroupActionPayload.ID)) {
            ClientTransport.send(new GroupActionPayload("LIST_MY", 0, "", ""));
        }
        rebuildWidgetsForView();
    }

    private void switchView(View next) {
        if (next != View.MEMBER_ACTIONS && !(this.view == View.MEMBER_ACTIONS && next == View.MANAGE)) {
            this.listScroll = 0;
        }
        this.view = next;
        if (next != View.MEMBER_ACTIONS) this.selectedMemberUuid = "";
        this.confirmDelete = false;
        this.pendingAdminDeleteId = -1;
        this.pendingAdminDeleteName = "";
        rebuildWidgetsForView();
    }

    private void rebuildWidgetsForView() {
        this.textColorPicker.close();
        this.emojiPickerOpen = false;
        this.buttons.clear();
        this.clearWidgets();
        this.primaryInput = null;
        this.secondaryInput = null;

        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;

        switch (this.view) {
            case CREATE -> {
                this.primaryInput = new EditBox(this.font, px + 18, py + 62, PANEL_W - 86, 18, Component.literal(tr("Название", "Name")));
                this.primaryInput.setMaxLength(GroupAppearance.MAX_RAW_NAME_LENGTH);
                this.primaryInput.setHint(Component.literal(tr("Введите название группы...", "Enter group name...")));
                this.addRenderableWidget(this.primaryInput);

                this.secondaryInput = new EditBox(this.font, px + 18, py + 132, PANEL_W - 36, 18, Component.literal(tr("Пароль", "Password")));
                this.secondaryInput.setMaxLength(32);
                this.secondaryInput.setHint(Component.literal(tr("Введите пароль...", "Enter password...")));
                this.secondaryInput.visible = this.createPrivate;
                this.addRenderableWidget(this.secondaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case BROWSE -> {
                this.primaryInput = new EditBox(this.font, px + 16, py + 38, PANEL_W - 116, 18,
                        Component.literal(tr("Поиск", "Search")));
                this.primaryInput.setMaxLength(GroupAppearance.MAX_RAW_NAME_LENGTH);
                this.primaryInput.setHint(Component.literal(tr("Поиск по названию...", "Search by name...")));
                this.addRenderableWidget(this.primaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case PASSWORD_PROMPT -> {
                this.primaryInput = new EditBox(this.font, px + 56, py + 114, PANEL_W - 112, 18, Component.literal(tr("Пароль", "Password")));
                this.primaryInput.setMaxLength(32);
                this.primaryInput.setHint(Component.literal(tr("Пароль группы...", "Group password...")));
                this.addRenderableWidget(this.primaryInput);
                this.setInitialFocus(this.primaryInput);
            }
            case MANAGE -> {
                GroupDetailsPayload details = ClientGroupsStore.get().currentDetails();
                if (details != null && details.groupId() == activeManageGroupId && canManage(details)) {
                    this.primaryInput = new EditBox(this.font, px + 16, py + 58, 126, 16, Component.literal(tr("Новое имя", "New name")));
                    this.primaryInput.setMaxLength(GroupAppearance.MAX_RAW_NAME_LENGTH);
                    this.primaryInput.setValue(details.name());
                    this.addRenderableWidget(this.primaryInput);
                }

                if (details != null && details.groupId() == activeManageGroupId && isSelfOwner(details)) {
                    this.secondaryInput = new EditBox(this.font, px + 16, py + 94, 126, 16, Component.literal(tr("Пароль", "Password")));
                    this.secondaryInput.setMaxLength(32);
                    this.secondaryInput.setHint(Component.literal(tr("Новый пароль...", "New password...")));
                    this.addRenderableWidget(this.secondaryInput);
                }
            }
            default -> { }
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor context, int mouseX, int mouseY, float delta) {
        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;
        int dim = 0x70080C12;
        context.fill(0, 0, this.width, py, dim);
        context.fill(0, py + PANEL_H, this.width, this.height, dim);
        context.fill(0, py, px, py + PANEL_H, dim);
        context.fill(px + PANEL_W, py, this.width, py + PANEL_H, dim);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        this.buttons.clear();
        this.palette = MessengerScreen.theme();

        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;

        ChatUiRenderer.drawDropShadow(ctx, px, py, PANEL_W, PANEL_H, 5);
        fillBackground(ctx, px, py, PANEL_W, PANEL_H, palette.bgDark());
        ChatUiRenderer.drawRoundedBorder(ctx, px, py, PANEL_W, PANEL_H, palette.divider());

        ChatUiRenderer.renderCloseButton(ctx, palette, px + PANEL_W - CLOSE_RIGHT, py + CLOSE_TOP,
                pendingAdminDeleteId > 0 ? -1 : mouseX, pendingAdminDeleteId > 0 ? -1 : mouseY,
                VoiceAudioEngine.get().messengerBackgroundTransparency());

        switch (this.view) {
            case MAIN -> renderMain(ctx, px, py, mouseX, mouseY);
            case CREATE -> renderCreate(ctx, px, py, mouseX, mouseY);
            case BROWSE -> renderBrowse(ctx, px, py,
                    pendingAdminDeleteId > 0 ? -1 : mouseX, pendingAdminDeleteId > 0 ? -1 : mouseY);
            case PASSWORD_PROMPT -> renderPasswordPrompt(ctx, px, py, mouseX, mouseY);
            case MANAGE -> renderManage(ctx, px, py, mouseX, mouseY);
            case MEMBER_ACTIONS -> renderMemberActions(ctx, px, py);
        }

        renderFields(ctx);
        renderStatusBanner(ctx, px, py);
        renderButtons(ctx, pendingAdminDeleteId > 0 || emojiPickerOpen || textColorPicker.isOpen() ? -1 : mouseX,
                pendingAdminDeleteId > 0 || emojiPickerOpen || textColorPicker.isOpen() ? -1 : mouseY);
        super.extractRenderState(ctx, mouseX, mouseY, delta);
        if (this.view == View.BROWSE && this.pendingAdminDeleteId > 0) {
            renderAdminDeleteModal(ctx, px, py, mouseX, mouseY);
        }
        if (this.emojiPickerOpen && this.primaryInput != null
                && (this.view == View.CREATE || this.view == View.MANAGE)) {
            this.emojiPicker.render(ctx, this.font, this.palette,
                    px + PANEL_W - 18 - EmojiPicker.width(8),
                    py + (this.view == View.CREATE ? 88 : 82), 8, mouseX, mouseY);
        }
        this.textColorPicker.render(ctx, this.font, this.width, this.height, mouseX, mouseY, delta);
    }

    private int background(int color) {
        return MessengerScreen.background(color, VoiceAudioEngine.get().messengerBackgroundTransparency());
    }

    private int secondaryText() {
        return palette.shadowText() ? palette.datePillText() : palette.muted();
    }

    private void fillBackground(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int color) {
        ChatUiRenderer.fillRoundedRect(ctx, x, y, w, h, background(color));
    }

    private void drawText(GuiGraphicsExtractor ctx, String value, int x, int y, int color) {
        ctx.text(this.font, value, x, y, color, palette.shadowText());
    }

    private void drawCenteredText(GuiGraphicsExtractor ctx, String value, int centerX, int y, int color) {
        drawText(ctx, value, centerX - this.font.width(value) / 2, y, color);
    }

    private String clipText(String value, int maxWidth) {
        if (this.font.width(value) <= maxWidth) return value;
        return this.font.plainSubstrByWidth(value, Math.max(8, maxWidth - 8)) + "...";
    }

    private void renderFields(GuiGraphicsExtractor ctx) {
        for (EditBox field : new EditBox[]{this.primaryInput, this.secondaryInput}) {
            if (field == null || !field.visible) continue;
            field.setBordered(false);
            field.setTextColor(palette.text());
            fillBackground(ctx, field.getX() - 3, field.getY() - 2,
                    field.getWidth() + 6, field.getHeight() + 4, palette.bubbleIn());
            ChatUiRenderer.drawRoundedBorder(ctx, field.getX() - 3, field.getY() - 2,
                    field.getWidth() + 6, field.getHeight() + 4,
                    field.isFocused() ? palette.accent() : palette.divider());
        }
    }

    private void renderMain(GuiGraphicsExtractor ctx, int px, int py, int mouseX, int mouseY) {
        var store = ClientGroupsStore.get();
        List<GroupsSnapshotPayload.GroupEntry> myGroups = store.myGroups();
        int count = myGroups.size();
        int max = store.maxGroups();

        drawText(ctx, tr("Групповые чаты", "Group Chats"), px + 16, py + 11, palette.text());
        String counter = count + "/" + max;
        int cw = this.font.width(counter) + 12;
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
        addBtn(px + 16, py + PANEL_H - 30, 158, 20, tr("Создать группу", "Create Group"), STYLE_SECONDARY, canCreate, () -> {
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

    private void renderCreate(GuiGraphicsExtractor ctx, int px, int py, int mouseX, int mouseY) {
        addBtn(px + PANEL_W - 60, py + 61, 20, 20, "palette", STYLE_SECONDARY, true, this::openTextColorPicker);
        addBtn(px + PANEL_W - 36, py + 61, 20, 20, "☺", STYLE_SECONDARY, true,
                () -> this.emojiPickerOpen = true);
        drawText(ctx, tr("Создание группы", "Create Group"), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        String rawName = this.primaryInput != null ? this.primaryInput.getValue() : "";
        int len = GroupAppearance.visibleNameLength(rawName);
        drawText(ctx, tr("Название группы", "Group Name"), px + 18, py + 48, palette.text());
        String counter = len + "/" + MAX_NAME_LEN;
        int counterColor = len == 0 ? secondaryText() : (len >= MAX_NAME_LEN ? 0xFFF2C964 : palette.online());
        drawText(ctx, counter,
                px + PANEL_W - 18 - this.font.width(counter), py + 48, counterColor);
        if (!rawName.isBlank()) ctx.text(this.font,
                ChatUiRenderer.clipText(this.font, GroupAppearance.renderName(rawName, GroupAppearance.DEFAULT_COLOR), PANEL_W - 36), px + 18, py + 81,
                palette.text(), palette.shadowText());

        drawText(ctx, tr("Тип доступа", "Access Type"), px + 18, py + 90, palette.text());
        addBtn(px + 18, py + 102, 156, 18, tr("Открытая", "Open"),
                !createPrivate ? STYLE_SELECTED : STYLE_SECONDARY, true, () -> {
                    createPrivate = false;
                    if (secondaryInput != null) secondaryInput.visible = false;
                });
        addBtn(px + 184, py + 102, 158, 18, tr("Закрытая (пароль)", "Private (password)"),
                createPrivate ? STYLE_SELECTED : STYLE_SECONDARY, true, () -> {
                    createPrivate = true;
                    if (secondaryInput != null) secondaryInput.visible = true;
                });

        if (this.createPrivate) {
            drawText(ctx, tr("Пароль группы", "Group Password"), px + 18, py + 121, palette.text());
        }

        boolean validName = this.primaryInput != null && !GroupAppearance.plainName(this.primaryInput.getValue()).trim().isEmpty()
                && len <= MAX_NAME_LEN && this.primaryInput.getValue().length() <= GroupAppearance.MAX_RAW_NAME_LENGTH;
        boolean validPw = !this.createPrivate || (this.secondaryInput != null && !this.secondaryInput.getValue().isBlank());
        addBtn(px + 16, py + PANEL_H - 30, 158, 20, tr("Назад", "Back"), STYLE_SECONDARY, true, () -> switchView(View.MAIN));
        addBtn(px + 186, py + PANEL_H - 30, 158, 20, tr("Создать", "Create"), STYLE_SECONDARY, validName && validPw, () -> {
            String name = this.primaryInput.getValue().trim();
            String pw = this.createPrivate && this.secondaryInput != null ? this.secondaryInput.getValue() : "";
            sendAction("CREATE", 0, name, pw);
        });
    }

    private void renderBrowse(GuiGraphicsExtractor ctx, int px, int py, int mouseX, int mouseY) {
        drawText(ctx, tr("Поиск групп", "Search Groups"), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        addBtn(px + PANEL_W - 94, py + 38, 78, 18, tr("Обновить", "Refresh"), STYLE_SECONDARY, true, () -> {
            String q = primaryInput != null ? primaryInput.getValue().trim() : "";
            sendAction("SEARCH", 0, q, "");
        });

        int fx = px + 14;
        int fy = py + 60;
        addBtn(fx, fy, 56, 16, tr("Все", "All"), browseFilter == BrowseFilter.ALL ? STYLE_SELECTED : STYLE_SECONDARY, true, () -> {
            browseFilter = BrowseFilter.ALL;
            listScroll = 0;
        });
        addBtn(fx + 60, fy, 74, 16, tr("Открытые", "Open"), browseFilter == BrowseFilter.OPEN ? STYLE_SELECTED : STYLE_SECONDARY, true, () -> {
            browseFilter = BrowseFilter.OPEN;
            listScroll = 0;
        });
        addBtn(fx + 138, fy, 74, 16, tr("Закрытые", "Closed"), browseFilter == BrowseFilter.CLOSED ? STYLE_SELECTED : STYLE_SECONDARY, true, () -> {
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
        boolean canAdminManage = ClientGroupsStore.get().canAdminDelete();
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
                        canAdminManage ? 126 : 72, g, mouseX, mouseY);
                int actionRight = px + PANEL_W - 20;
                if (canAdminManage) {
                    addBtn(actionRight - 54, ry + 3, 54, 18, tr("Удалить", "Delete"), STYLE_DANGER, true, () -> {
                        pendingAdminDeleteId = g.id();
                        pendingAdminDeleteName = g.name();
                    });
                    actionRight -= 58;
                }
                if (g.isMember()) {
                    drawText(ctx, tr("Участник", "Member"), actionRight - 54, ry + 8, palette.online());
                } else if (canAdminManage) {
                    addBtn(actionRight - 62, ry + 3, 62, 18, tr("Войти", "Join"), STYLE_SECONDARY, true, () -> {
                        ClientGroupsStore.get().clearStatus();
                        sendAction("ADMIN_JOIN", g.id(), "", "");
                    });
                } else {
                    boolean canJoin = ClientGroupsStore.get().myGroups().size() < ClientGroupsStore.get().maxGroups();
                    addBtn(actionRight - 62, ry + 3, 62, 18, tr("Вступить", "Join"), STYLE_SECONDARY, canJoin, () -> {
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

    private void renderAdminDeleteModal(GuiGraphicsExtractor ctx, int px, int py, int mouseX, int mouseY) {
        int mw = 240;
        int mh = 84;
        int mx = px + (PANEL_W - mw) / 2;
        int my = py + (PANEL_H - mh) / 2;
        // Text uses depth testing too: the complete modal must be above the underlying widgets.
        ctx.pose().pushMatrix();
        ctx.nextStratum();
        // Preserve the overlay's alpha; background() replaces it with the user's panel opacity.
        ctx.fill(px + 1, py + 1, px + PANEL_W - 1, py + PANEL_H - 1, 0x30000000);
        ctx.fill(mx - 2, my - 2, mx + mw + 2, my + mh + 2, 0xFFE05252);
        ctx.fill(mx, my, mx + mw, my + mh, 0xFF000000 | palette.panelBar());
        drawCenteredText(ctx, tr("Удалить группу?", "Delete group?"), mx + mw / 2, my + 12, palette.text());
        Component groupLabel = ChatUiRenderer.clipText(this.font,
                GroupAppearance.renderName(pendingAdminDeleteName, GroupAppearance.DEFAULT_COLOR), mw - 24);
        ctx.text(this.font, groupLabel, mx + (mw - this.font.width(groupLabel)) / 2,
                my + 26, palette.text(), palette.shadowText());
        renderButton(ctx, new UiButton(mx + 20, my + 50, 92, 20, tr("Подтвердить", "Confirm"), STYLE_DANGER, true, () -> {}), mouseX, mouseY);
        renderButton(ctx, new UiButton(mx + mw - 112, my + 50, 92, 20, tr("Отмена", "Cancel"), STYLE_SECONDARY, true, () -> {}), mouseX, mouseY);
        ctx.pose().popMatrix();
    }

    private void renderPasswordPrompt(GuiGraphicsExtractor ctx, int px, int py, int mouseX, int mouseY) {
        drawText(ctx, tr("Вход в закрытую группу", "Join Private Group"), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        drawCenteredText(ctx, GroupAppearance.plainName(pendingJoinGroupName),
                px + PANEL_W / 2, py + 74, palette.accent());
        drawCenteredText(ctx, tr("Введите пароль для подключения:", "Enter password to join:"),
                px + PANEL_W / 2, py + 94, palette.text());

        boolean hasInput = this.primaryInput != null && !this.primaryInput.getValue().isBlank();
        addBtn(px + 56, py + 148, 118, 20, tr("Отмена", "Cancel"), STYLE_SECONDARY, true, () -> switchView(View.BROWSE));
        addBtn(px + 186, py + 148, 118, 20, tr("Вступить", "Join"), STYLE_SECONDARY, hasInput, () ->
                sendAction("JOIN", pendingJoinGroupId, primaryInput.getValue(), ""));
    }

    private void renderManage(GuiGraphicsExtractor ctx, int px, int py, int mouseX, int mouseY) {
        GroupDetailsPayload d = ClientGroupsStore.get().currentDetails();
        if (d == null || d.groupId() != activeManageGroupId) {
            drawCenteredText(ctx, tr("Загрузка данных группы...", "Loading group data..."),
                    px + PANEL_W / 2, py + 110, secondaryText());
            addBtn(px + 16, py + PANEL_H - 30, 110, 20, tr("Назад", "Back"), STYLE_SECONDARY, true, () -> switchView(View.MAIN));
            return;
        }

        boolean isOwner = isSelfOwner(d);
        boolean canManage = canManage(d);
        ctx.text(this.font, ChatUiRenderer.clipText(this.font,
                Component.literal(tr("Группа: ", "Group: ")).append(GroupAppearance.renderName(d.name(), d.chatColor())),
                PANEL_W - CLOSE_RIGHT - 20),
                px + 16, py + 11, palette.text(), palette.shadowText());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());

        String access = d.hasPassword() ? tr("Закрытая (пароль)", "Private (password)") : tr("Открытая", "Open");
        drawText(ctx,
                tr("Владелец: ", "Owner: ") + d.ownerName() + "  •  " + access, px + 16, py + 34, secondaryText());

        if (canManage) {
            int len = this.primaryInput != null ? GroupAppearance.visibleNameLength(this.primaryInput.getValue()) : 0;
            drawText(ctx, tr("Имя (", "Name (") + len + "/" + MAX_NAME_LEN + ")", px + 16, py + 47, secondaryText());
            addBtn(px + 148, py + 57, 18, 18, "☺", STYLE_SECONDARY, this.primaryInput != null,
                    () -> this.emojiPickerOpen = true);
            if (this.primaryInput != null) {
                ctx.text(this.font, ChatUiRenderer.clipText(this.font,
                        GroupAppearance.renderName(this.primaryInput.getValue(), d.chatColor()), PANEL_W - 110),
                        px + 90, py + 47, palette.text(), palette.shadowText());
            }
            addBtn(px + 172, py + 57, 86, 18, tr("Переимен.", "Rename"), STYLE_SECONDARY,
                    this.primaryInput != null && !GroupAppearance.plainName(this.primaryInput.getValue()).isBlank() && len <= MAX_NAME_LEN,
                    () -> sendAction("RENAME", d.groupId(), this.primaryInput.getValue().trim(), ""));
        }

        if (isOwner) {
            drawText(ctx, tr("Пароль", "Password"), px + 16, py + 83, secondaryText());
            addBtn(px + 148, py + 93, 86, 18, tr("Задать", "Set"), STYLE_SECONDARY,
                    this.secondaryInput != null && !this.secondaryInput.getValue().isBlank(),
                    () -> sendAction("SET_PASSWORD", d.groupId(), this.secondaryInput.getValue(), ""));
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
                    px + 16, py + (canManage ? 83 : 49), secondaryText());
        }

        if (canManage) {
            addBtn(px + 16, py + (isOwner ? 138 : 98), 150, 16, tr("Оформление группы", "Group appearance"), STYLE_SECONDARY, true,
                    () -> openGroupAppearance(d));
            String[] modes = {tr("Обычный", "Normal"), tr("Открытый", "Open"), tr("Изолированный", "Isolated")};
            int mode = Math.max(0, Math.min(2, d.groupMode()));
            addBtn(px + 174, py + (isOwner ? 138 : 98), 170, 16, tr("Голос: ", "Voice: ") + modes[mode], STYLE_SECONDARY, true,
                    () -> sendAction("SET_MODE", d.groupId(), dmmessenger.groups.GroupVoiceMode.values()[(mode + 1) % 3].name(), ""));
        }
        int membersTop = py + (isOwner ? 158 : canManage ? 118 : 64);
        int membersH = py + 212 - membersTop;
        drawText(ctx, tr("Участники (", "Members (") + d.members().size() + ")",
                px + 16, membersTop, palette.text());

        int listTop = membersTop + 12;
        int rowH = 20;
        int visible = Math.max(1, (membersH - 12) / rowH);
        int maxScroll = Math.max(0, d.members().size() - visible);
        listScroll = Math.max(0, Math.min(listScroll, maxScroll));

        for (int i = 0; i < visible && i + listScroll < d.members().size(); i++) {
            var m = d.members().get(i + listScroll);
            int ry = listTop + i * rowH;
            boolean memberIsOwner = m.uuid().equals(d.ownerUuid());
            boolean actionable = canManageMember(d, m);
            fillBackground(ctx, px + 16, ry, PANEL_W - 32, rowH - 2, palette.panelBar());
            String role = memberRole(d, m);
            int roleRight = px + PANEL_W - (actionable ? 112 : 22);
            int roleX = roleRight - this.font.width(role);
            ctx.text(this.font, ChatUiRenderer.clipText(this.font,
                    Component.literal(m.name()), roleX - px - 30), px + 22, ry + 5,
                    memberIsOwner ? 0xFFF2C964 : palette.text(), palette.shadowText());
            drawText(ctx, role, roleX, ry + 5, secondaryText());

            if (actionable) {
                addBtn(px + PANEL_W - 104, ry + 1, 84, 16, tr("Действия", "Actions"), STYLE_SECONDARY, true, () -> {
                    selectedMemberUuid = m.uuid();
                    switchView(View.MEMBER_ACTIONS);
                });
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

    private void renderMemberActions(GuiGraphicsExtractor ctx, int px, int py) {
        drawText(ctx, tr("Действия с участником", "Member actions"), px + 16, py + 11, palette.text());
        ctx.fill(px + 12, py + 28, px + PANEL_W - 12, py + 29, palette.divider());
        addBtn(px + 16, py + PANEL_H - 30, 100, 20, tr("Назад", "Back"), STYLE_SECONDARY, true,
                () -> switchView(View.MANAGE));

        GroupDetailsPayload details = ClientGroupsStore.get().currentDetails();
        if (details == null || details.groupId() != activeManageGroupId) return;
        var member = details.members().stream().filter(entry -> entry.uuid().equals(selectedMemberUuid))
                .findFirst().orElse(null);
        if (member == null || !canManageMember(details, member)) return;

        ctx.text(this.font, ChatUiRenderer.clipText(this.font,
                Component.literal(member.name()), PANEL_W - 32), px + 16, py + 45, palette.text(), palette.shadowText());
        drawText(ctx, memberRole(details, member), px + 16, py + 60, secondaryText());

        boolean isOwner = isSelfOwner(details);
        if (isOwner) {
            addBtn(px + 16, py + 84, 158, 20, tr("Передать владение", "Transfer ownership"), STYLE_WARN, true,
                    () -> sendAction("TRANSFER", details.groupId(), member.uuid(), ""));
            addBtn(px + 16, py + 112, 158, 20,
                    member.moderator() ? tr("Понизить", "Demote") : tr("Повысить", "Promote"), STYLE_SECONDARY, true,
                    () -> sendAction("SET_MODERATOR", details.groupId(), member.uuid(), Boolean.toString(!member.moderator())));
        }
        addBtn(px + 16, py + (isOwner ? 140 : 84), 158, 20, tr("Кикнуть", "Kick"), STYLE_DANGER, true,
                () -> sendAction("KICK", details.groupId(), member.uuid(), ""));
        if (ClientCallStore.inGroup(details.groupId())) {
            var voiceMember = ClientCallStore.snapshot().participants().stream()
                    .filter(entry -> entry.playerId().toString().equals(member.uuid())).findFirst().orElse(null);
            if (voiceMember != null) {
                int voiceY = py + (isOwner ? 168 : 112);
                addBtn(px + 16, voiceY, 158, 20, voiceMember.muted() ? tr("Разрешить микрофон", "Unmute microphone")
                                : tr("Выключить микрофон", "Mute microphone"), STYLE_SECONDARY, !ClientCallStore.transitionPending(),
                        () -> ClientCallStore.setParticipantMuted(voiceMember.playerId(), !voiceMember.muted()));
                addBtn(px + 16, voiceY + 28, 158, 20, tr("Убрать из голоса", "Remove from voice"), STYLE_DANGER,
                        !ClientCallStore.transitionPending(), () -> ClientCallStore.kick(voiceMember.playerId()));
            }
        }
    }

    private static String memberRole(GroupDetailsPayload details, GroupDetailsPayload.MemberEntry member) {
        if (member.uuid().equals(details.ownerUuid())) return tr("Владелец", "Owner");
        return member.moderator() ? tr("Модератор", "Moderator") : tr("Участник", "Member");
    }

    private void renderGroupRow(
            GuiGraphicsExtractor ctx, int x, int y, int w, int h, int reservedRight,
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
        ctx.text(this.font, ChatUiRenderer.clipText(this.font,
                GroupAppearance.renderName(g.name(), g.chatColor()), maxTextWidth),
                textX, y + 4, palette.text(), palette.shadowText());
        String meta = tr("Участников: ", "Members: ") + g.memberCount() + "  •  Владелец: " + g.ownerName();
        drawText(ctx, clipText(meta, maxTextWidth), textX, y + 14, secondaryText());
    }

    private void drawLockIcon(GuiGraphicsExtractor ctx, int x, int y, int color) {
        ctx.fill(x + 2, y, x + 6, y + 1, color);
        ctx.fill(x + 1, y + 1, x + 2, y + 4, color);
        ctx.fill(x + 6, y + 1, x + 7, y + 4, color);
        ctx.fill(x, y + 4, x + 8, y + 9, color);
        ctx.fill(x + 3, y + 5, x + 5, y + 7, palette.panelBar());
    }

    private void renderStatusBanner(GuiGraphicsExtractor ctx, int px, int py) {
        String msg = ClientGroupsStore.get().statusMessage();
        if ((msg == null || msg.isEmpty()) && (view == View.MANAGE || view == View.MEMBER_ACTIONS))
            msg = ClientCallStore.groupStatus(activeManageGroupId);
        if (msg == null || msg.isEmpty()) return;
        boolean err = ClientGroupsStore.get().statusError();
        int bw = Math.min(PANEL_W - 24, this.font.width(msg) + 16);
        int bx = px + (PANEL_W - bw) / 2;
        int by = py + PANEL_H + 6;
        fillBackground(ctx, bx, by, bw, 16, err ? 0xFF8A3440 : palette.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, bx, by, bw, 16, err ? 0xFFE55B5B : palette.online());
        drawCenteredText(ctx, msg, px + PANEL_W / 2, by + 4, palette.text());
    }

    private void renderButtons(GuiGraphicsExtractor ctx, int mouseX, int mouseY) {
        for (UiButton btn : this.buttons) {
            renderButton(ctx, btn, pendingAdminDeleteId > 0 ? -1 : mouseX,
                    pendingAdminDeleteId > 0 ? -1 : mouseY);
        }
    }

    private void renderButton(GuiGraphicsExtractor ctx, UiButton btn, int mouseX, int mouseY) {
        if ("palette".equals(btn.label())) {
            TextColorPicker.renderButton(ctx, btn.x(), btn.y(), btn.w(), btn.h(), mouseX, mouseY);
            return;
        }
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
                case STYLE_SELECTED -> {
                    fill = hovered ? palette.dialogHover() : palette.buttonIdle();
                    border = palette.accent();
                    text = palette.text();
                }
                case STYLE_DANGER -> {
                    fill = hovered ? 0xFFB84658 : palette.buttonIdle();
                    border = hovered ? 0xFFE05260 : palette.divider();
                    text = hovered ? 0xFFFFFFFF : palette.text();
                }
                case STYLE_WARN -> {
                    fill = hovered ? 0xFF805514 : palette.buttonIdle();
                    border = hovered ? 0xFFD2A451 : palette.divider();
                    text = hovered ? 0xFFFFFFFF : palette.text();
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
        int ty = btn.y() + (btn.h() - this.font.lineHeight) / 2 + 1;
        if ("☺".equals(btn.label())) ty++;
        drawCenteredText(ctx, btn.label(), btn.x() + btn.w() / 2, ty, text);
    }

    private void addBtn(int x, int y, int w, int h, String label, int style, boolean enabled, Runnable action) {
        this.buttons.add(new UiButton(x, y, w, h, label, style, enabled, action));
    }

    private void playClick() {
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(
                    SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (this.textColorPicker.isOpen()) return this.textColorPicker.mouseClicked(event, doubleClick);
        if (this.emojiPickerOpen) {
            String glyph = button == InputConstants.MOUSE_BUTTON_LEFT ? this.emojiPicker.glyphAt(mouseX, mouseY) : null;
            if (glyph != null && this.primaryInput != null) {
                this.primaryInput.insertText(glyph);
                this.setFocused(this.primaryInput);
                playClick();
            } else {
                this.emojiPickerOpen = false;
            }
            return true;
        }
        if (this.view == View.BROWSE && this.pendingAdminDeleteId > 0) {
            if (button == InputConstants.MOUSE_BUTTON_LEFT) {
                int mx = (this.width - 240) / 2;
                int my = (this.height - 84) / 2;
                if (mouseX >= mx + 20 && mouseX <= mx + 112 && mouseY >= my + 50 && mouseY <= my + 70) {
                    playClick();
                    String q = primaryInput != null ? primaryInput.getValue().trim() : "";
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
        if (button == InputConstants.MOUSE_BUTTON_LEFT) {
            int px = (this.width - PANEL_W) / 2;
            int py = (this.height - PANEL_H) / 2;
            if (ChatUiRenderer.closeButtonContains(px + PANEL_W - CLOSE_RIGHT, py + CLOSE_TOP, mouseX, mouseY)) {
                playClick();
                onClose();
                return true;
            }
            for (UiButton btn : this.buttons) {
                if (btn.contains(mouseX, mouseY)) {
                    playClick();
                    btn.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (this.textColorPicker.isOpen()) return this.textColorPicker.mouseDragged(event, deltaX, deltaY);
        return this.emojiPickerOpen || this.pendingAdminDeleteId > 0 || super.mouseDragged(event, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        return this.textColorPicker.isOpen() || this.emojiPickerOpen || this.pendingAdminDeleteId > 0 || super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (this.textColorPicker.isOpen() || this.emojiPickerOpen || this.pendingAdminDeleteId > 0) return true;
        if (verticalAmount != 0) {
            if (view != View.MEMBER_ACTIONS) listScroll = Math.max(0, listScroll - (int) Math.signum(verticalAmount));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int keyCode = event.key(), scanCode = event.keycode(), modifiers = event.modifiers();
        if (this.textColorPicker.isOpen()) return this.textColorPicker.keyPressed(event);
        if (keyCode == InputConstants.KEY_ESCAPE && this.emojiPickerOpen) {
            this.emojiPickerOpen = false;
            return true;
        }
        if (this.pendingAdminDeleteId > 0) {
            if (keyCode == InputConstants.KEY_ESCAPE) {
                pendingAdminDeleteId = -1;
                pendingAdminDeleteName = "";
            }
            return true;
        }
        if (keyCode == InputConstants.KEY_ESCAPE && this.view != View.MAIN) {
            switchView(switch (this.view) {
                case PASSWORD_PROMPT -> View.BROWSE;
                case MEMBER_ACTIONS -> View.MANAGE;
                default -> View.MAIN;
            });
            return true;
        }
        if (keyCode == InputConstants.KEY_RETURN && this.view == View.BROWSE && this.primaryInput != null) {
            sendAction("SEARCH", 0, this.primaryInput.getValue().trim(), "");
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (this.textColorPicker.isOpen()) return this.textColorPicker.charTyped(event);
        return this.pendingAdminDeleteId > 0 || super.charTyped(event);
    }

    private void openTextColorPicker() {
        if (this.primaryInput == null) return;
        this.emojiPickerOpen = false;
        this.setFocused(this.primaryInput);
        this.textColorPicker.open(this.font, this.primaryInput, GroupAppearance.MAX_RAW_NAME_LENGTH, true);
    }

    private void openGroupAppearance(GroupDetailsPayload details) {
        if (this.primaryInput == null || !canManage(details)) return;
        this.emojiPickerOpen = false;
        this.setFocused(this.primaryInput);
        this.primaryInput.moveCursorToEnd(false);
        this.textColorPicker.openGroupAppearance(this.font, this.primaryInput,
                GroupAppearance.MAX_RAW_NAME_LENGTH, details.chatColor(),
                () -> sendAction("RENAME", details.groupId(), this.primaryInput.getValue().trim(), ""));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private boolean isSelfOwner(GroupDetailsPayload d) {
        String self = selfUuid();
        return !self.isEmpty() && d.ownerUuid().equals(self);
    }

    private String selfUuid() {
        return this.minecraft == null || this.minecraft.player == null ? "" : this.minecraft.player.getStringUUID();
    }

    private boolean canManage(GroupDetailsPayload details) {
        String self = selfUuid();
        return !self.isEmpty() && (details.ownerUuid().equals(self)
                || details.members().stream().anyMatch(member -> member.uuid().equals(self) && member.moderator()));
    }

    private boolean canManageMember(GroupDetailsPayload details, GroupDetailsPayload.MemberEntry member) {
        return !member.uuid().equals(selfUuid()) && !member.uuid().equals(details.ownerUuid())
                && (isSelfOwner(details) || (!member.moderator() && canManage(details)));
    }

    private static void sendAction(String action, long groupId, String arg1, String arg2) {
        if ("GET_DETAILS".equals(action)) ClientGroupsStore.get().expectDetails(groupId);
        if (ClientTransport.canSend(GroupActionPayload.ID)) {
            ClientTransport.send(new GroupActionPayload(action, groupId, arg1, arg2));
        }
    }
}
