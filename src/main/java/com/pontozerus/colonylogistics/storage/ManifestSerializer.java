package com.pontozerus.colonylogistics.storage;

import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.domain.DeliveryKind;
import com.pontozerus.colonylogistics.domain.DeliveryManifest;
import com.pontozerus.colonylogistics.domain.DeliveryState;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/** Conversão determinística entre o domínio puro e NBT / ItemStack. */
public final class ManifestSerializer
{
    private static final String TAG_ID = "id";
    private static final String TAG_KIND = "kind";
    private static final String TAG_ORIGIN = "origin";
    private static final String TAG_DEST = "dest";
    private static final String TAG_DIMENSION = "dimension";
    private static final String TAG_STATE = "state";
    private static final String TAG_TRANSPORT = "transport";
    private static final String TAG_COURIER_CITIZEN = "courierCitizen";
    private static final String TAG_COURIER_ENTITY = "courierEntity";
    private static final String TAG_WAYPOINTS = "waypoints";
    private static final String TAG_LEG = "activeLeg";
    private static final String TAG_CREATED = "createdAt";
    private static final String TAG_UPDATED = "updatedAt";
    private static final String TAG_PROGRESS = "lastProgressTick";
    private static final String TAG_DEATH_POS = "deathPos";
    private static final String TAG_ERROR = "lastError";
    private static final String TAG_CARGO = "cargo";
    private static final String TAG_ITEM = "item";
    private static final String TAG_COUNT = "count";
    private static final String TAG_NBT = "nbt";

    private ManifestSerializer()
    {
    }

    public static CompoundTag encode(final DeliveryManifest m)
    {
        final CompoundTag tag = new CompoundTag();
        tag.putUUID(TAG_ID, m.getId());
        tag.putString(TAG_KIND, m.getKind().name());
        tag.putInt(TAG_ORIGIN, m.getOriginColonyId());
        tag.putInt(TAG_DEST, m.getDestColonyId());
        tag.putString(TAG_DIMENSION, m.getDimension());
        tag.putString(TAG_STATE, m.getState().name());
        tag.putString(TAG_TRANSPORT, m.getTransportModeId());
        if (m.getCourierCitizenId() != null)
        {
            tag.putInt(TAG_COURIER_CITIZEN, m.getCourierCitizenId());
        }
        if (m.getCourierEntityId() != null)
        {
            tag.putInt(TAG_COURIER_ENTITY, m.getCourierEntityId());
        }
        final ListTag waypoints = new ListTag();
        for (final RoutePoint p : m.getWaypoints())
        {
            waypoints.add(new net.minecraft.nbt.IntArrayTag(new int[]{p.x(), p.y(), p.z()}));
        }
        tag.put(TAG_WAYPOINTS, waypoints);
        tag.putInt(TAG_LEG, m.getActiveLegIndex());
        tag.putLong(TAG_CREATED, m.getCreatedAt());
        tag.putLong(TAG_UPDATED, m.getUpdatedAt());
        tag.putLong(TAG_PROGRESS, m.getLastProgressTick());
        if (m.getDeathPos() != null)
        {
            tag.putIntArray(TAG_DEATH_POS, new int[]{m.getDeathPos().x(), m.getDeathPos().y(), m.getDeathPos().z()});
        }
        tag.putString(TAG_ERROR, m.getLastError());

        final ListTag cargo = new ListTag();
        for (final CargoEntry entry : m.getCargo())
        {
            final CompoundTag entryTag = new CompoundTag();
            entryTag.putString(TAG_ITEM, entry.itemId());
            entryTag.putInt(TAG_COUNT, entry.count());
            if (!entry.nbtBase64().isEmpty())
            {
                entryTag.putString(TAG_NBT, entry.nbtBase64());
            }
            cargo.add(entryTag);
        }
        tag.put(TAG_CARGO, cargo);
        return tag;
    }

    public static DeliveryManifest decode(final CompoundTag tag)
    {
        final UUID id = tag.getUUID(TAG_ID);
        final DeliveryKind kind = DeliveryKind.valueOf(tag.getString(TAG_KIND));
        final int origin = tag.getInt(TAG_ORIGIN);
        final int dest = tag.getInt(TAG_DEST);
        final String dimension = tag.getString(TAG_DIMENSION);
        final DeliveryState state = DeliveryState.valueOf(tag.getString(TAG_STATE));

        final List<CargoEntry> cargo = new ArrayList<>();
        for (final Tag t : tag.getList(TAG_CARGO, Tag.TAG_COMPOUND))
        {
            final CompoundTag entryTag = (CompoundTag) t;
            final CargoEntry entry = new CargoEntry(entryTag.getString(TAG_ITEM), entryTag.getInt(TAG_COUNT),
                    entryTag.getString(TAG_NBT));
            validateEntry(entry);
            cargo.add(entry);
        }

        final DeliveryManifest.Builder b = DeliveryManifest.builder(id, kind, origin, dest, dimension, cargo)
                .state(state)
                .transportModeId(tag.contains(TAG_TRANSPORT) ? tag.getString(TAG_TRANSPORT) : "foot")
                .activeLegIndex(tag.getInt(TAG_LEG))
                .timestamps(tag.getLong(TAG_CREATED), tag.getLong(TAG_UPDATED), tag.getLong(TAG_PROGRESS))
                .lastError(tag.getString(TAG_ERROR));

        if (tag.contains(TAG_COURIER_CITIZEN))
        {
            b.courier(tag.getInt(TAG_COURIER_CITIZEN),
                    tag.contains(TAG_COURIER_ENTITY) ? tag.getInt(TAG_COURIER_ENTITY) : null);
        }
        final List<RoutePoint> waypoints = new ArrayList<>();
        for (final Tag t : tag.getList(TAG_WAYPOINTS, Tag.TAG_INT_ARRAY))
        {
            final int[] arr = ((net.minecraft.nbt.IntArrayTag) t).getAsIntArray();
            if (arr.length != 3)
            {
                throw new IllegalArgumentException("Waypoint inválido no manifesto " + id);
            }
            waypoints.add(new RoutePoint(arr[0], arr[1], arr[2]));
        }
        b.waypoints(waypoints);
        if (tag.contains(TAG_DEATH_POS))
        {
            final int[] arr = tag.getIntArray(TAG_DEATH_POS);
            if (arr.length == 3)
            {
                b.deathPos(new RoutePoint(arr[0], arr[1], arr[2]));
            }
        }
        return b.build();
    }

    /** Converte um ItemStack em CargoEntry, preservando NBT de forma determinística. */
    public static CargoEntry toCargoEntry(final ItemStack stack)
    {
        if (stack.isEmpty())
        {
            throw new IllegalArgumentException("ItemStack vazio não pode virar linha de carga");
        }
        final Registry<Item> registry = BuiltInRegistries.ITEM;
        final ResourceLocation key = registry.getKey(stack.getItem());
        if (key == null)
        {
            throw new IllegalArgumentException("Item sem registro: " + stack.getItem());
        }
        return new CargoEntry(key.toString(), stack.getCount(), encodeNbt(stack.getTag()));
    }

    /** Valida item e NBT no carregamento, antes de qualquer transação física (A3-12). */
    public static void validateEntry(final CargoEntry entry)
    {
        if (ResourceLocation.tryParse(entry.itemId()) == null)
        {
            throw new IllegalArgumentException("itemId inválido: " + entry.itemId());
        }
        if (!entry.nbtBase64().isEmpty())
        {
            decodeNbt(entry.nbtBase64());
        }
    }

    public static ItemStack toItemStack(final CargoEntry entry)
    {
        final ResourceLocation key = ResourceLocation.tryParse(entry.itemId());
        if (key == null || !BuiltInRegistries.ITEM.containsKey(key))
        {
            throw new IllegalArgumentException("Item desconhecido no manifesto: " + entry.itemId());
        }
        final ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(key), entry.count());
        if (!entry.nbtBase64().isEmpty())
        {
            stack.setTag(decodeNbt(entry.nbtBase64()));
        }
        return stack;
    }

    public static List<CargoEntry> toCargoEntries(final List<ItemStack> stacks)
    {
        final List<CargoEntry> entries = new ArrayList<>();
        for (final ItemStack stack : stacks)
        {
            if (!stack.isEmpty())
            {
                entries.add(toCargoEntry(stack));
            }
        }
        return CargoEntry.merge(entries);
    }

    public static String encodeNbt(final CompoundTag tag)
    {
        if (tag == null || tag.isEmpty())
        {
            return "";
        }
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(baos))
        {
            NbtIo.write(canonicalize(tag), out);
            return Base64.getEncoder().encodeToString(baos.toByteArray());
        }
        catch (final IOException e)
        {
            throw new UncheckedIOException("Falha ao serializar NBT de carga", e);
        }
    }

    public static CompoundTag decodeNbt(final String base64)
    {
        if (base64 == null || base64.isEmpty())
        {
            return new CompoundTag();
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(base64))))
        {
            return NbtIo.read(in);
        }
        catch (final IOException | IllegalArgumentException e)
        {
            throw new IllegalArgumentException("NBT de carga corrompido", e);
        }
    }

    /**
     * Converte entradas em ItemStacks respeitando o tamanho máximo de pilha de cada item (A3-04).
     * Preserva o NBT de cada entrada em todas as pilhas geradas.
     */
    public static List<ItemStack> toItemStacks(final List<CargoEntry> entries)
    {
        final List<ItemStack> stacks = new ArrayList<>();
        for (final CargoEntry entry : entries)
        {
            final ResourceLocation key = ResourceLocation.tryParse(entry.itemId());
            if (key == null || !BuiltInRegistries.ITEM.containsKey(key))
            {
                throw new IllegalArgumentException("Item desconhecido no manifesto: " + entry.itemId());
            }
            final int maxStack = BuiltInRegistries.ITEM.get(key).getDefaultInstance().getMaxStackSize();
            if (maxStack <= 0)
            {
                throw new IllegalStateException("Tamanho máximo de pilha inválido para " + entry.itemId());
            }
            for (final int count : splitCounts(entry.count(), maxStack))
            {
                final ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(key), count);
                if (!entry.nbtBase64().isEmpty())
                {
                    stack.setTag(decodeNbt(entry.nbtBase64()));
                }
                stacks.add(stack);
            }
        }
        return stacks;
    }

    /** Subdivide uma contagem em pilhas válidas sem dependência de registro de itens. */
    public static List<Integer> splitCounts(final int count, final int maxStack)
    {
        if (count <= 0 || maxStack <= 0)
        {
            throw new IllegalArgumentException("count e maxStack devem ser positivos");
        }
        final List<Integer> parts = new ArrayList<>();
        int remaining = count;
        while (remaining > 0)
        {
            final int part = Math.min(remaining, maxStack);
            parts.add(part);
            remaining -= part;
        }
        return parts;
    }

    /** Ordena chaves de CompoundTags recursivamente para Base64 canônico e comparação estável. */
    private static CompoundTag canonicalize(final CompoundTag tag)
    {
        final CompoundTag sorted = new CompoundTag();
        final List<String> keys = new ArrayList<>(tag.getAllKeys());
        java.util.Collections.sort(keys);
        for (final String key : keys)
        {
            sorted.put(key, canonicalizeTag(tag.get(key)));
        }
        return sorted;
    }

    private static net.minecraft.nbt.Tag canonicalizeTag(final net.minecraft.nbt.Tag tag)
    {
        if (tag instanceof CompoundTag compound)
        {
            return canonicalize(compound);
        }
        if (tag instanceof ListTag list)
        {
            final ListTag sorted = new ListTag();
            for (final Tag element : list)
            {
                sorted.add(canonicalizeTag(element));
            }
            return sorted;
        }
        return tag;
    }
}
