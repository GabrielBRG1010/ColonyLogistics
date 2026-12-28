package com.pontozerus.colonylogistics.network;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.mojang.logging.LogUtils;
import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.domain.DeliveryManifest;
import com.pontozerus.colonylogistics.integration.ColonyAccess;
import com.pontozerus.colonylogistics.logistics.DeliveryManager;
import com.pontozerus.colonylogistics.logistics.WarehouseSnapshotService;
import com.pontozerus.colonylogistics.storage.ManifestSerializer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** CLIENT -> SERVER: ação da aba nativa da Warehouse (enviar, pedir, cancelar, atualizar). */
public record WarehouseActionMessage(int colonyId, BlockPos warehousePos, String action,
                                     String itemId, int count, int peerColonyId, UUID manifestId)
{
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int FOOT_CAPACITY = 512;
    private static final double MAX_INTERACTION_DISTANCE_SQR = 100.0D;

    public static void encode(final WarehouseActionMessage msg, final FriendlyByteBuf buf)
    {
        if (msg.warehousePos == null)
        {
            throw new IllegalArgumentException("warehousePos não pode ser nulo");
        }
        buf.writeInt(msg.colonyId);
        buf.writeBlockPos(msg.warehousePos);
        buf.writeUtf(msg.action == null ? "" : msg.action, 32);
        buf.writeUtf(msg.itemId == null ? "" : msg.itemId, 256);
        buf.writeInt(msg.count);
        buf.writeInt(msg.peerColonyId);
        WarehouseCodec.writeOptionalUuid(buf, msg.manifestId);
    }

    public static WarehouseActionMessage decode(final FriendlyByteBuf buf)
    {
        return new WarehouseActionMessage(buf.readInt(), buf.readBlockPos(), buf.readUtf(32),
                buf.readUtf(256), buf.readInt(), buf.readInt(), WarehouseCodec.readOptionalUuid(buf));
    }

    public static void handle(final WarehouseActionMessage msg, final Supplier<NetworkEvent.Context> ctx)
    {
        final NetworkEvent.Context context = ctx.get();
        if (!context.getDirection().getReceptionSide().isServer())
        {
            context.setPacketHandled(true);
            return;
        }
        context.enqueueWork(() -> execute(msg, context.getSender()));
        context.setPacketHandled(true);
    }

    private static void execute(final WarehouseActionMessage msg, final ServerPlayer player)
    {
        if (player == null)
        {
            return;
        }
        final ServerLevel level = player.serverLevel();
        final String status = runAction(msg, player, level);
        try
        {
            ColonyLogisticsNetwork.sendToPlayer(player, WarehouseSnapshotService.build(level, msg.colonyId, status));
        }
        catch (final RuntimeException e)
        {
            LOGGER.error("ColonyLogistics: falha ao enviar snapshot para {} após ação {}",
                    player.getGameProfile().getName(), msg.action, e);
        }
    }

    private static String runAction(final WarehouseActionMessage msg, final ServerPlayer player, final ServerLevel level)
    {
        try
        {
            if (msg.warehousePos == null)
            {
                return "Posição da Warehouse inválida";
            }
            final IColony colony = ColonyAccess.find(level, msg.colonyId);
            if (colony == null)
            {
                return "Colônia não encontrada";
            }
            if (!colony.getDimension().location().equals(level.dimension().location()))
            {
                return "Colônia em outra dimensão";
            }
            if (!isWarehouseOfColony(colony, msg.warehousePos))
            {
                return "Posição não corresponde a uma Warehouse desta colônia";
            }
            if (player.distanceToSqr(msg.warehousePos.getX() + 0.5D,
                    msg.warehousePos.getY() + 0.5D, msg.warehousePos.getZ() + 0.5D) > MAX_INTERACTION_DISTANCE_SQR)
            {
                return "Aproxime-se da Warehouse para operar";
            }
            final DeliveryManager manager = DeliveryManager.get(level);
            final String action = msg.action == null ? "" : msg.action;
            return switch (action)
            {
                case "REFRESH" -> "";
                case "CANCEL" -> {
                    if (msg.manifestId == null)
                    {
                        yield "Manifesto inválido";
                    }
                    final DeliveryManifest manifest = manager.getManifest(msg.manifestId);
                    if (manifest == null)
                    {
                        yield "Manifesto não encontrado";
                    }
                    if (manifest.getOriginColonyId() != msg.colonyId
                            && manifest.getDestColonyId() != msg.colonyId)
                    {
                        yield "Manifesto não pertence a esta colônia";
                    }
                    manager.cancel(msg.manifestId);
                    yield "Entrega cancelada";
                }
                case "SEND", "PICKUP" -> {
                    if (msg.peerColonyId == msg.colonyId)
                    {
                        yield "Origem e destino não podem ser a mesma colônia";
                    }
                    final IColony peer = msg.peerColonyId < 0 ? null : ColonyAccess.find(level, msg.peerColonyId);
                    if (peer == null || !peer.getDimension().location().equals(level.dimension().location()))
                    {
                        yield "Colônia parceira não encontrada nesta dimensão";
                    }
                    final ResourceLocation id = msg.itemId == null ? null : ResourceLocation.tryParse(msg.itemId);
                    if (id == null || !BuiltInRegistries.ITEM.containsKey(id))
                    {
                        yield "Item desconhecido";
                    }
                    final Item item = BuiltInRegistries.ITEM.get(id);
                    if (item == null || item == Items.AIR)
                    {
                        yield "Item desconhecido";
                    }
                    if (msg.count < 1 || msg.count > FOOT_CAPACITY)
                    {
                        yield "Quantidade inválida (1-" + FOOT_CAPACITY + ")";
                    }
                    final ItemStack stack = new ItemStack(item, msg.count);
                    if (stack.isEmpty())
                    {
                        yield "Pilha de item inválida";
                    }
                    final List<CargoEntry> cargo = ManifestSerializer.toCargoEntries(List.of(stack));
                    final DeliveryManifest created = action.equals("SEND")
                            ? manager.createSend(msg.colonyId, msg.peerColonyId, cargo)
                            : manager.createPickup(msg.colonyId, msg.peerColonyId, cargo);
                    yield (action.equals("SEND") ? "Enviado" : "Pedido")
                            + " -> colônia " + msg.peerColonyId + " [" + created.getId().toString().substring(0, 8) + "]";
                }
                default -> "Ação desconhecida";
            };
        }
        catch (final IllegalArgumentException | IllegalStateException e)
        {
            LOGGER.warn("ColonyLogistics: ação {} rejeitada na aba da colônia {}: {}",
                    msg.action, msg.colonyId, e.getMessage());
            return e.getMessage() == null ? "Operação recusada" : e.getMessage();
        }
        catch (final RuntimeException e)
        {
            LOGGER.error("ColonyLogistics: erro interno na ação {} da colônia {}", msg.action, msg.colonyId, e);
            return "Falha interna na operação";
        }
    }

    private static boolean isWarehouseOfColony(final IColony colony, final BlockPos pos)
    {
        for (final IWareHouse wh : colony.getServerBuildingManager().getWareHouses())
        {
            if (wh != null && pos.equals(wh.getPosition()))
            {
                return true;
            }
        }
        return false;
    }
}
