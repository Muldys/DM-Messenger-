package dmmessenger.forge;

import dmmessenger.DMMessenger;
import dmmessenger.forge.client.ForgeClientPlatform;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(DMMessenger.ID)
public final class ForgeMod {
    public ForgeMod() {
        ForgeNetwork.initialize();
        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) new ForgeServerBootstrap();
        if (FMLEnvironment.dist == Dist.CLIENT) ForgeClientPlatform.initialize();
    }
}
