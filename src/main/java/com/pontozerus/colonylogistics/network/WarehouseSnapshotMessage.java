package com.pontozerus.colonylogistics.network;

import com.pontozerus.colonylogistics.domain.DeliveryHistoryEntry;
import com.pontozerus.colonylogistics.gui.WindowWarehouseLogistics;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.List;
import java.util.function.Supplier;

/** SERVER -> CLIENT: snapshot do histórico e dos manifestos ativos da Warehouse. */
public record WarehouseSnapshotMessage(int colonyId, String status,
                                       List<DeliveryHistoryEntry> history,
                                       List<WarehouseActiveEntry> active)
{
    private static final int MAX_ENTRIES = 250;

    public static void encode(final WarehouseSnapshotMessage msg, final FriendlyByteBuf buf)
    {
        buf.writeInt(msg.colonyId);
        buf.writeUtf(msg.status == null ? "" : msg.status, 256);
        buf.writeInt(Math.min(msg.history.size(), MAX_ENTRIES));
        for (int i = 0; i < Math.min(msg.history.size(), MAX_ENTRIES); i++)
        {
            WarehouseCodec.writeHistory(buf, msg.history.get(i));
        }
        buf.writeInt(Math.min(msg.active.size(), MAX_ENTRIES));
        for (int i = 0; i < Math.min(msg.active.size(), MAX_ENTRIES); i++)
        {
            WarehouseCodec.writeActive(buf, msg.active.get(i));
        }
    }

    public static WarehouseSnapshotMessage decode(final FriendlyByteBuf buf)
    {
        return new WarehouseSnapshotMessage(buf.readInt(), buf.readUtf(256),
                WarehouseCodec.readHistoryList(buf, MAX_ENTRIES),
                WarehouseCodec.readActiveList(buf, MAX_ENTRIES));
    }

    public static void handle(final WarehouseSnapshotMessage msg, final Supplier<NetworkEvent.Context> ctx)
    {
        final NetworkEvent.Context context = ctx.get();
        if (context.getDirection().getReceptionSide().isClient())
        {
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> ClientAction.apply(msg)));
        }
        context.setPacketHandled(true);
    }

    /** Isola a referência client-only numa classe própria para nunca carregá-la no servidor dedicado. */
    private static final class ClientAction
    {
        static void apply(final WarehouseSnapshotMessage msg)
        {
            WindowWarehouseLogistics.applySnapshot(msg);
        }
    }
}
