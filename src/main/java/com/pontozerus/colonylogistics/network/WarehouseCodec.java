package com.pontozerus.colonylogistics.network;

import com.pontozerus.colonylogistics.domain.DeliveryHistoryEntry;
import com.pontozerus.colonylogistics.domain.DeliveryKind;
import com.pontozerus.colonylogistics.domain.DeliveryState;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Codec binário das mensagens da aba da Warehouse (sem ItemStack na rede). */
public final class WarehouseCodec
{
    private WarehouseCodec()
    {
    }

    public static void writeHistory(final FriendlyByteBuf buf, final DeliveryHistoryEntry e)
    {
        buf.writeUUID(e.manifestId());
        buf.writeEnum(e.kind());
        buf.writeEnum(e.state());
        buf.writeInt(e.originColonyId());
        buf.writeInt(e.destColonyId());
        buf.writeUtf(e.itemId(), 256);
        buf.writeInt(e.count());
        buf.writeLong(e.timestamp());
    }

    public static DeliveryHistoryEntry readHistory(final FriendlyByteBuf buf)
    {
        return new DeliveryHistoryEntry(buf.readUUID(), buf.readEnum(DeliveryKind.class),
                buf.readEnum(DeliveryState.class), buf.readInt(), buf.readInt(),
                buf.readUtf(256), buf.readInt(), buf.readLong());
    }

    public static void writeActive(final FriendlyByteBuf buf, final WarehouseActiveEntry e)
    {
        buf.writeUUID(e.manifestId());
        buf.writeEnum(e.kind());
        buf.writeEnum(e.state());
        buf.writeInt(e.originColonyId());
        buf.writeInt(e.destColonyId());
        buf.writeUtf(e.itemSummary(), 256);
        buf.writeInt(e.totalItems());
        buf.writeUtf(e.courier(), 64);
    }

    public static WarehouseActiveEntry readActive(final FriendlyByteBuf buf)
    {
        return new WarehouseActiveEntry(buf.readUUID(), buf.readEnum(DeliveryKind.class),
                buf.readEnum(DeliveryState.class), buf.readInt(), buf.readInt(),
                buf.readUtf(256), buf.readInt(), buf.readUtf(64));
    }

    public static List<DeliveryHistoryEntry> readHistoryList(final FriendlyByteBuf buf, final int max)
    {
        final int size = Math.min(buf.readInt(), max);
        final List<DeliveryHistoryEntry> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++)
        {
            result.add(readHistory(buf));
        }
        return result;
    }

    public static List<WarehouseActiveEntry> readActiveList(final FriendlyByteBuf buf, final int max)
    {
        final int size = Math.min(buf.readInt(), max);
        final List<WarehouseActiveEntry> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++)
        {
            result.add(readActive(buf));
        }
        return result;
    }

    public static UUID readOptionalUuid(final FriendlyByteBuf buf)
    {
        return buf.readBoolean() ? buf.readUUID() : null;
    }

    public static void writeOptionalUuid(final FriendlyByteBuf buf, final UUID id)
    {
        buf.writeBoolean(id != null);
        if (id != null)
        {
            buf.writeUUID(id);
        }
    }
}
