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
        ForgeNetwork.initialize();
        DistExecutor.unsafeRunWhenOn(Dist.DEDICATED_SERVER, () -> () -> new ForgeServerBootstrap());
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            ForgeClientPlatform.initialize(context.getModEventBus());
        });
    }
}
