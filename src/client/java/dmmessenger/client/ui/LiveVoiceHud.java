package dmmessenger.client.ui;

import dmmessenger.client.LiveVoiceClientController;
import dmmessenger.client.ClientHudSettings;
import dmmessenger.client.ui.MessengerScreen.ThemePalette;
import dmmessenger.client.ui.VoiceHudRoster.Entry;
import dmmessenger.client.ui.VoiceHudRoster.Member;
import dmmessenger.protocol.CallMessages.CallSnapshot;
import dmmessenger.protocol.CallMessages.Participant;
import dmmessenger.client.ClientCallStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.network.chat.Component;

/** Compact speaker heads and the original microphone/headphone indicators above the hotbar. */
public final class LiveVoiceHud {
    private static final int WIDTH = 24, HEIGHT = 32;
    private static final int WHITE = 0xFFFFFFFF, GREEN = 0xFF55E878, RED = 0xFFFF6262;
    private static final int[] MICROPHONE = rasterize(false, false);
    private static final int[] MUTED_MICROPHONE = rasterize(false, true);
    private static final int[] DEAFENED = rasterize(true, true);
    private static final VoiceHudRoster ROSTER = new VoiceHudRoster();
    private static final int HEAD_SIZE = 20, HEAD_GAP = 4;

    private LiveVoiceHud() { }

    public static void render(GuiGraphicsExtractor context) {
        var client = Minecraft.getInstance();
        if (client.player == null || !LiveVoiceClientController.connected()) {
            ROSTER.clear();
            return;
        }
        if (client.gui.hud.isHidden()) return;
        if (ClientHudSettings.speakerHeads()) renderSpeakers(context, client);
        else ROSTER.clear();
        if (!ClientHudSettings.voiceIndicators()) return;
        if (client.gui.screen() != null) return;
        boolean deafened = LiveVoiceClientController.deafened();
        int width = deafened ? 23 : 10;
        int x = (context.guiWidth() - width) / 2;
        int y = context.guiHeight() -
                (client.gameMode != null && client.gameMode.canHurtPlayer() ? 68 : 44);
        boolean muted = LiveVoiceClientController.muted() || LiveVoiceClientController.deafened()
                || LiveVoiceClientController.serverMuted();
        int color = muted ? RED : LiveVoiceClientController.speaking() ? GREEN : WHITE;
        icon(context, x, y, muted ? MUTED_MICROPHONE : MICROPHONE, color);
        if (deafened) icon(context, x + 13, y, DEAFENED, RED);
    }

    private static void renderSpeakers(GuiGraphicsExtractor context, Minecraft client) {
        var handler = client.getConnection();
        if (handler == null) { ROSTER.clear(); return; }
        var talking = new HashSet<>(LiveVoiceClientController.speakingPlayers());
        UUID self = client.player.getUUID();
        if (LiveVoiceClientController.speaking()) talking.add(self);
        var members = new ArrayList<VoiceHudRoster.Member>();
        UUID scope = null;
        if (ClientCallStore.active()) {
            var snapshot = ClientCallStore.snapshot();
            scope = snapshot.conversationId();
            for (var member : snapshot.participants()) members.add(new VoiceHudRoster.Member(
                    member.playerId(), member.name(), member.muted(), member.deafened()));
        } else {
            // Proximity HUD contains only audible recent speakers, never the full player list.
            talking.stream().sorted().forEach(id -> {
                var player = handler.getPlayerInfo(id);
                String name = player != null ? player.getProfile().name()
                        : id.equals(self) ? client.player.getGameProfile().name() : "";
                members.add(new VoiceHudRoster.Member(id, name, false, false));
            });
        }
        var entries = ROSTER.update(handler, scope, members, talking, System.nanoTime());
        int x = 7, y = 7;
        var theme = MessengerScreen.theme();
        int mouseX = (int) (client.mouseHandler.xpos() * context.guiWidth() / client.getWindow().getScreenWidth());
        int mouseY = (int) (client.mouseHandler.ypos() * context.guiHeight() / client.getWindow().getScreenHeight());
        VoiceHudRoster.Member hovered = null;
        for (var entry : entries) {
            var member = entry.member();
            var player = handler.getPlayerInfo(member.id());
            if (entry.speaking()) {
                context.fill(x - 2, y - 2, x + HEAD_SIZE + 2, y + HEAD_SIZE + 2, 0xA0000000);
                context.outline(x - 1, y - 1, HEAD_SIZE + 2, HEAD_SIZE + 2, theme.accent());
            }
            PlayerFaceExtractor.extractRenderState(context, player == null ? DefaultPlayerSkin.get(member.id())
                    : player.getSkin(), x, y, HEAD_SIZE);
            if (member.muted() || member.deafened()) {
                context.fill(x + HEAD_SIZE - 4, y + HEAD_SIZE - 4, x + HEAD_SIZE, y + HEAD_SIZE, RED);
            }
            if (client.gui.screen() != null && mouseX >= x && mouseX < x + HEAD_SIZE
                    && mouseY >= y && mouseY < y + HEAD_SIZE) hovered = member;
            y += HEAD_SIZE + HEAD_GAP;
        }
        if (hovered != null && !hovered.name().isBlank()) {
            String state = hovered.deafened() ? ModText.tr(" (звук выключен)", " (deafened)")
                    : hovered.muted() ? ModText.tr(" (микрофон выключен)", " (muted)") : "";
            context.setTooltipForNextFrame(client.font, Component.literal(hovered.name() + state), mouseX, mouseY);
        }
    }

    private static void icon(GuiGraphicsExtractor context, int x, int y, int[] glyph, int color) {
        context.pose().pushMatrix();
        context.pose().translate(x, y);
        context.pose().scale(.4F, .4F);
        // Keep the full coverage raster while reducing only its on-screen size.
        drawGlyph(context, -1, 0, glyph, 0xB0000000);
        drawGlyph(context, 1, 0, glyph, 0xB0000000);
        drawGlyph(context, 0, -1, glyph, 0xB0000000);
        drawGlyph(context, 0, 1, glyph, 0xB0000000);
        drawGlyph(context, 0, 0, glyph, color);
        context.pose().popMatrix();
    }

    private static void drawGlyph(GuiGraphicsExtractor context, int left, int top, int[] glyph, int color) {
        for (int row = 0; row < HEIGHT; row++) for (int column = 0; column < WIDTH; column++) {
            int coverage = glyph[row * WIDTH + column];
            if (coverage == 0) continue;
            int alpha = (color >>> 24) * coverage / 255;
            context.fill(left + column, top + row, left + column + 1, top + row + 1,
                    (alpha << 24) | (color & 0xFFFFFF));
        }
    }

    /** Supersample our own capsule, cradle and rounded base once, never during a frame. */
    private static int[] rasterize(boolean headphones, boolean crossed) {
        int[] coverage = new int[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
            int hits = 0;
            for (int sy = 0; sy < 4; sy++) for (int sx = 0; sx < 4; sx++) {
                double px = x + (sx + .5) / 4, py = y + (sy + .5) / 4;
                boolean filled = headphones ? headphones(px, py) : microphone(px, py);
                if (crossed) {
                    // Clear a narrow gap around the diagonal so the mute slash stays distinct.
                    double distance = Math.abs(px + py - 27) / Math.sqrt(2);
                    if (distance < 2.4) filled = distance < 1.15 && px >= 1 && px <= 23;
                }
                if (filled) hits++;
            }
            coverage[y * WIDTH + x] = (hits * 255 + 8) / 16;
        }
        return coverage;
    }

    private static boolean microphone(double x, double y) {
        boolean capsule = rounded(x, y, 6, 1, 18, 20, 6);
        boolean grille = rounded(x, y, 9, 7, 15, 8.3, .65)
                || rounded(x, y, 9, 11, 15, 12.3, .65)
                || rounded(x, y, 9, 15, 15, 16.3, .65);
        boolean cradle = rounded(x, y, 2, 5, 22, 26, 10)
                && !rounded(x, y, 4.5, 3, 19.5, 23.5, 7.5) && y >= 13;
        return capsule && !grille || cradle || rounded(x, y, 10.5, 24, 13.5, 30, 1.5)
                || rounded(x, y, 6, 29, 18, 32, 1.5);
    }

    private static boolean headphones(double x, double y) {
        return rounded(x, y, 1, 5, 23, 28, 11) && !rounded(x, y, 4, 8, 20, 31, 8) && y < 20
                || rounded(x, y, 1, 17, 7, 28, 3) || rounded(x, y, 17, 17, 23, 28, 3);
    }

    private static boolean rounded(double x, double y, double left, double top,
                                   double right, double bottom, double radius) {
        if (x < left || x > right || y < top || y > bottom) return false;
        double dx = x - Math.max(left + radius, Math.min(right - radius, x));
        double dy = y - Math.max(top + radius, Math.min(bottom - radius, y));
        return dx * dx + dy * dy <= radius * radius;
    }
}
