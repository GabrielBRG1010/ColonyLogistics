package com.pontozerus.colonylogistics.storage;

import com.pontozerus.colonylogistics.domain.DeliveryHistoryEntry;
import com.pontozerus.colonylogistics.domain.DeliveryKind;
import com.pontozerus.colonylogistics.domain.DeliveryState;
import net.minecraft.nbt.CompoundTag;

/** Serialização NBT do histórico: apenas campos primitivos e UUID, nunca ItemStack. */
public final class HistorySerializer
{
    private static final String TAG_MANIFEST = "manifestId";
    private static final String TAG_KIND = "kind";
    private static final String TAG_STATE = "state";
    private static final String TAG_ORIGIN = "origin";
    private static final String TAG_DEST = "dest";
    private static final String TAG_ITEM = "item";
    private static final String TAG_COUNT = "count";
    private static final String TAG_TIME = "time";

    private HistorySerializer()
    {
    }

    public static CompoundTag encode(final DeliveryHistoryEntry entry)
    {
        final CompoundTag tag = new CompoundTag();
        tag.putUUID(TAG_MANIFEST, entry.manifestId());
        tag.putString(TAG_KIND, entry.kind().name());
        tag.putString(TAG_STATE, entry.state().name());
        tag.putInt(TAG_ORIGIN, entry.originColonyId());
        tag.putInt(TAG_DEST, entry.destColonyId());
        tag.putString(TAG_ITEM, entry.itemId());
        tag.putInt(TAG_COUNT, entry.count());
        tag.putLong(TAG_TIME, entry.timestamp());
        return tag;
    }

    public static DeliveryHistoryEntry decode(final CompoundTag tag)
    {
        return new DeliveryHistoryEntry(
                tag.getUUID(TAG_MANIFEST),
                DeliveryKind.valueOf(tag.getString(TAG_KIND)),
                DeliveryState.valueOf(tag.getString(TAG_STATE)),
                tag.getInt(TAG_ORIGIN),
                tag.getInt(TAG_DEST),
                tag.getString(TAG_ITEM),
                tag.getInt(TAG_COUNT),
                tag.getLong(TAG_TIME));
    }
}
