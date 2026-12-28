package com.pontozerus.colonylogistics.network;

import com.pontozerus.colonylogistics.client.CourierHighlightClient;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** SERVER -> CLIENT: destaca por 4,3 s a entidade do estafeta responsável pela entrega. */
public record CourierHighlightMessage(int entityId)
{
    public static void encode(final CourierHighlightMessage msg, final FriendlyByteBuf buf)
    {
        buf.writeInt(msg.entityId);
    }

    public static CourierHighlightMessage decode(final FriendlyByteBuf buf)
    {
        return new CourierHighlightMessage(buf.readInt());
    }

    public static void handle(final CourierHighlightMessage msg, final Supplier<NetworkEvent.Context> ctx)
    {
        final NetworkEvent.Context context = ctx.get();
        if (context.getDirection().getReceptionSide().isClient())
        {
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAction.run(msg.entityId)));
        }
        context.setPacketHandled(true);
    }

    /** Isola a referência client-only numa classe própria para nunca carregá-la no servidor dedicado. */
    private static final class ClientAction
    {
        static void run(final int entityId)
        {
            CourierHighlightClient.highlight(entityId);
        }
    }
}
