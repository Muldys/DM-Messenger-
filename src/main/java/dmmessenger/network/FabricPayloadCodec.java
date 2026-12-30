package dmmessenger.network;

import dmmessenger.protocol.WireBuffer;
import dmmessenger.protocol.WireCodec;
import dmmessenger.protocol.WireDecodeException;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.util.function.Function;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;

final class FabricPayloadCodec {
    private FabricPayloadCodec() { }

    static final StreamCodec<FriendlyByteBuf, net.minecraft.network.chat.Component> COMPONENT = StreamCodec.of(
            FriendlyByteBuf::writeComponent, FriendlyByteBuf::readComponent);

    static <P, M> StreamCodec<FriendlyByteBuf, P> bind(WireCodec<M> codec, Function<P, M> toProtocol,
                                                       Function<M, P> fromProtocol) {
        return bind(codec, toProtocol, fromProtocol, false);
    }

    static <P, M> StreamCodec<FriendlyByteBuf, P> bindServerbound(WireCodec<M> codec, Function<P, M> toProtocol,
                                                                 Function<M, P> fromProtocol) {
        return bind(codec, toProtocol, fromProtocol, true);
    }

    private static <P, M> StreamCodec<FriendlyByteBuf, P> bind(WireCodec<M> codec, Function<P, M> toProtocol,
                                                            Function<M, P> fromProtocol, boolean serverbound) {
        return StreamCodec.of((buffer, payload) -> {
            try {
                codec.encode(new FabricBuffer(buffer), toProtocol.apply(payload));
            } catch (IllegalArgumentException exception) {
                throw new EncoderException(exception.getMessage(), exception);
            }
        }, buffer -> {
            if (serverbound) FabricPacketIngress.beforeDecode(buffer.readableBytes());
            try {
                M value = codec.decode(new FabricBuffer(buffer));
                if (serverbound && buffer.isReadable()) throw new WireDecodeException("Trailing payload bytes");
                return fromProtocol.apply(value);
            } catch (WireDecodeException exception) {
                if (serverbound) FabricPacketIngress.malformed();
                throw new DecoderException(exception.getMessage(), exception);
            }
        });
    }

    static <T> WireCodec<T> platformCodec(StreamCodec<? super FriendlyByteBuf, T> codec) {
        // The text codec runs during bind(), with its original registry-aware buffer.
        return WireCodec.of((buffer, text) -> codec.encode(((FabricBuffer) buffer).delegate, text),
                buffer -> codec.decode(((FabricBuffer) buffer).delegate));
    }

    private static final class FabricBuffer extends WireBuffer {
        private final FriendlyByteBuf delegate;

        private FabricBuffer(FriendlyByteBuf delegate) {
            this.delegate = delegate;
        }

        @Override
        public int readableBytes() {
            return delegate.readableBytes();
        }

        @Override
        protected int readUnsignedByte() {
            return delegate.readUnsignedByte();
        }

        @Override
        protected void readBytes(byte[] bytes) {
            delegate.readBytes(bytes);
        }

        @Override
        protected void writeByte(int value) {
            delegate.writeByte(value);
        }

        @Override
        protected void writeBytes(byte[] bytes) {
            delegate.writeBytes(bytes);
        }
    }
}
