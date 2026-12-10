package dmmessenger.client.platform.fabric;

import dmmessenger.client.DMMessengerClient;
import net.fabricmc.api.ClientModInitializer;

public final class FabricClientInitializer implements ClientModInitializer {
    @Override public void onInitializeClient() { DMMessengerClient.initialize(new FabricClientPlatform()); }
}
