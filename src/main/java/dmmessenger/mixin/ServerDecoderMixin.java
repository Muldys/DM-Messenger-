package dmmessenger.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dmmessenger.network.FabricPacketIngress;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.handler.DecoderHandler;
import org.spongepowered.asm.mixin.Mixin;
import java.util.List;

@Mixin(DecoderHandler.class)
public abstract class ServerDecoderMixin {
    @WrapMethod(method = "decode")
    private void dmmessenger$decode(ChannelHandlerContext context, ByteBuf buffer, List<Object> output,
                                    Operation<Void> original) {
        FabricPacketIngress.enter(context);
        try { original.call(context, buffer, output); }
        finally { FabricPacketIngress.exit(); }
    }
}
