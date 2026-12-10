package dmmessenger.forge;

import dmmessenger.DMMessenger;
import dmmessenger.forge.client.ForgeClientPlatform;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(DMMessenger.ID)
public final class ForgeMod {
    public ForgeMod(FMLJavaModLoadingContext context) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            ForgeNetwork.initialize();
            ForgeClientPlatform.initialize(context.getModEventBus());
        });
    }
}
