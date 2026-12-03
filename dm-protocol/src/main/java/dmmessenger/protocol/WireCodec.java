package dmmessenger.protocol;

import java.util.function.BiConsumer;
import java.util.function.Function;

public interface WireCodec<T> {
    void encode(WireBuffer buffer, T value);

    T decode(WireBuffer buffer);

    static <T> WireCodec<T> of(BiConsumer<WireBuffer, T> encoder, Function<WireBuffer, T> decoder) {
        return new WireCodec<>() {
            @Override
            public void encode(WireBuffer buffer, T value) {
                encoder.accept(buffer, value);
            }

            @Override
            public T decode(WireBuffer buffer) {
                return decoder.apply(buffer);
            }
        };
    }
}
