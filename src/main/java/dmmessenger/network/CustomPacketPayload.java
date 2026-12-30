package dmmessenger.network;

import net.minecraft.resources.ResourceLocation;

/** Typed custom-channel message independent of the loader's 1.20.1 transport. */
public interface CustomPacketPayload {
    Type<? extends CustomPacketPayload> type();

    record Type<T extends CustomPacketPayload>(ResourceLocation id) { }
}
