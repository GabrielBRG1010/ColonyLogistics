package com.pontozerus.colonylogistics.network;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

/** Canal Forge do add-on (registrado no FMLCommonSetupEvent). */
public final class ColonyLogisticsNetwork
{
    public static final ResourceLocation CHANNEL_ID = ResourceLocation.tryBuild("colonylogistics", "main");
    private static final String PROTOCOL = "1";

    private static SimpleChannel channel;

    private ColonyLogisticsNetwork()
    {
    }

    public static void register()
    {
        if (channel != null)
        {
            return;
        }
        final SimpleChannel ch = NetworkRegistry.newSimpleChannel(
                CHANNEL_ID, () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);
        ch.registerMessage(0, CourierHighlightMessage.class,
                CourierHighlightMessage::encode, CourierHighlightMessage::decode,
                CourierHighlightMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(1, WarehouseActionMessage.class,
                WarehouseActionMessage::encode, WarehouseActionMessage::decode,
                WarehouseActionMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(2, WarehouseSnapshotMessage.class,
                WarehouseSnapshotMessage::encode, WarehouseSnapshotMessage::decode,
                WarehouseSnapshotMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        channel = ch;
    }

    public static void sendToAll(final Object msg)
    {
        if (channel != null)
        {
            channel.send(PacketDistributor.ALL.noArg(), msg);
        }
    }

    public static void sendToPlayer(final ServerPlayer player, final Object msg)
    {
        if (channel != null)
        {
            channel.send(PacketDistributor.PLAYER.with(() -> player), msg);
        }
    }

    public static void sendToServer(final Object msg)
    {
        if (channel != null)
        {
            channel.send(PacketDistributor.SERVER.noArg(), msg);
        }
    }
}
