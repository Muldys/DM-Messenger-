package dmmessenger.forge.mixin;

import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** LuckPerms 5.4.140 contains an SRG invocation while Forge 52 runs with Mojang mappings. */
@Pseudo
@Mixin(targets = "me.lucko.luckperms.forge.capabilities.UserCapability", remap = false)
public interface LuckPermsCompatibilityMixin {
    @Redirect(method = "<clinit>", at = @At(value = "INVOKE", remap = false, target =
            "Lnet/minecraft/resources/ResourceLocation;m_339182_(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;"),
            require = 0, expect = 0, allow = 1, remap = false)
    private static Identifier dmmessenger$useRuntimeIdentifier(String namespace, String path) {
        return Identifier.of(namespace, path);
    }
}
