package dmmessenger.client.ui;

import org.junit.jupiter.api.Test;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.contextualbar.LocatorBar;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.waypoints.PartialTickSupplier;
import net.minecraft.world.waypoints.TrackedWaypoint;
import static org.junit.jupiter.api.Assertions.*;

class LocatorBarMixinSignatureTest {
    @Test void minecraft263MarkerHookStillReceivesTheVanillaAuthorizedWaypoint() throws Exception {
        var marker = LocatorBar.class.getDeclaredMethod("lambda$extractRenderState$1", Entity.class, Level.class,
                PartialTickSupplier.class, GuiGraphicsExtractor.class, int.class, TrackedWaypoint.class);
        assertEquals(void.class, marker.getReturnType());
        assertTrue(java.lang.reflect.Modifier.isPrivate(marker.getModifiers()));
    }
}
