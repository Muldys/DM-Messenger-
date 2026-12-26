package dmmessenger.client.ui;

import dmmessenger.client.LiveVoiceClientController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/** Original rounded glyphs, centered above the hotbar without a surrounding panel. */
public final class LiveVoiceHud {
    private static final int WIDTH = 24, HEIGHT = 32;
    private static final int WHITE = 0xFFFFFFFF, GREEN = 0xFF55E878, RED = 0xFFFF6262;
    private static final int[] MICROPHONE = rasterize(false, false);
    private static final int[] MUTED_MICROPHONE = rasterize(false, true);
    private static final int[] DEAFENED = rasterize(true, true);

    private LiveVoiceHud() { }

    public static void render(DrawContext context) {
        var client = MinecraftClient.getInstance();
        if (client.player == null || client.options.hudHidden || client.currentScreen != null
                || !LiveVoiceClientController.connected()) return;
        boolean deafened = LiveVoiceClientController.deafened();
        int width = deafened ? 23 : 10;
        int x = (context.getScaledWindowWidth() - width) / 2;
        int y = context.getScaledWindowHeight() -
                (client.interactionManager != null && client.interactionManager.hasStatusBars() ? 68 : 44);
        boolean muted = LiveVoiceClientController.muted() || LiveVoiceClientController.deafened()
                || LiveVoiceClientController.serverMuted();
        int color = muted ? RED : LiveVoiceClientController.speaking() ? GREEN : WHITE;
        icon(context, x, y, muted ? MUTED_MICROPHONE : MICROPHONE, color);
        if (deafened) icon(context, x + 13, y, DEAFENED, RED);
    }

    private static void icon(DrawContext context, int x, int y, int[] glyph, int color) {
        context.getMatrices().push();
        context.getMatrices().translate(x, y, 0);
        context.getMatrices().scale(.4F, .4F, 1);
        // Keep the full coverage raster while reducing only its on-screen size.
        drawGlyph(context, -1, 0, glyph, 0xB0000000);
        drawGlyph(context, 1, 0, glyph, 0xB0000000);
        drawGlyph(context, 0, -1, glyph, 0xB0000000);
        drawGlyph(context, 0, 1, glyph, 0xB0000000);
        drawGlyph(context, 0, 0, glyph, color);
        context.getMatrices().pop();
    }

    private static void drawGlyph(DrawContext context, int left, int top, int[] glyph, int color) {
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
