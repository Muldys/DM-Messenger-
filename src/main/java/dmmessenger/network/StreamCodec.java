package dmmessenger.network;

import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.network.FriendlyByteBuf;

/** Buffer codec shared by Fabric and Forge's legacy custom-channel transport. */
public interface StreamCodec<B extends FriendlyByteBuf, T> {
    void encode(B buffer, T value);
    T decode(B buffer);

    static <B extends FriendlyByteBuf, T> StreamCodec<B, T> of(BiConsumer<B, T> encoder, Function<B, T> decoder) {
        return new StreamCodec<>() {
            @Override public void encode(B buffer, T value) { encoder.accept(buffer, value); }
            @Override public T decode(B buffer) { return decoder.apply(buffer); }
        };
    }
}
