package dmmessenger.forge.mixin;

import net.minecraft.util.Identifier;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.ChannelBuilder;
import net.minecraftforge.network.EventNetworkChannel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Backports optional plugin messaging for the LuckPerms build published for Forge 1.21.1. */
@Mixin(value = ChannelBuilder.class, remap = false)
public abstract class ForgeLuckPermsChannelMixin {
    @Shadow @Final private Identifier name;

    @Shadow public abstract ChannelBuilder optional();

    @Inject(method = "eventNetworkChannel", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void dmmessenger$allowClientsWithoutLuckPerms(CallbackInfoReturnable<EventNetworkChannel> callback) {
        if (!"luckperms".equals(name.getNamespace()) || !"update".equals(name.getPath())) return;
        var luckPerms = ModList.get().getModContainerById("luckperms");
        if (luckPerms.isPresent() && "5.4.140".equals(luckPerms.get().getModInfo().getVersion().toString())) {
            optional();
        }
    }
}
