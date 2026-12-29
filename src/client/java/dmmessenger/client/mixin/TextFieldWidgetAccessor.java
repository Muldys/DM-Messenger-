package dmmessenger.client.mixin;

import net.minecraft.client.gui.components.EditBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = EditBox.class, remap = false)
public interface TextFieldWidgetAccessor {
    @Accessor("highlightPos")
    int dmmessenger$getSelectionEnd();
}
