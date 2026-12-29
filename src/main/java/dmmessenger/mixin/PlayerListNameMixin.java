package dmmessenger.mixin;

import dmmessenger.server.PlayerListNameOverride;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ServerPlayer.class, remap = false)
public abstract class PlayerListNameMixin implements PlayerListNameOverride {
    @Unique private Component dmmessenger$listName;

    @Override public Component dmmessenger$listName() { return dmmessenger$listName; }

    @Override public boolean dmmessenger$setListName(Component name) {
        if (java.util.Objects.equals(dmmessenger$listName, name)) return false;
        dmmessenger$listName = name;
        return true;
    }

    @Inject(method = "getTabListDisplayName", at = @At("RETURN"), cancellable = true)
    private void dmmessenger$listName(CallbackInfoReturnable<Component> result) {
        if (dmmessenger$listName != null) result.setReturnValue(dmmessenger$listName);
    }
}
