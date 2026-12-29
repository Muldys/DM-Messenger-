package dmmessenger.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = CommandSourceStack.class, remap = false)
public interface CommandSourceStackAccessor {
    @Accessor("source") CommandSource dmmessenger$commandSource();
}
