package com.pontozerus.colonylogistics.domain;

import java.util.Objects;

/**
 * Linha de carga serializável sem dependência de classes do Minecraft.
 * {@code itemId} é o identificador de registro (ex.: {@code "minecraft:oak_log"}),
 * {@code nbtBase64} é a representação Base64 determinística do NBT (ou {@code ""} se ausente).
 */
public record CargoEntry(String itemId, int count, String nbtBase64)
{
    public CargoEntry
    {
        if (itemId == null || itemId.isBlank())
        {
            throw new IllegalArgumentException("itemId não pode ser nulo ou vazio");
        }
        if (count <= 0)
        {
            throw new IllegalArgumentException("count deve ser positivo: " + count);
        }
        itemId = itemId.trim();
        nbtBase64 = nbtBase64 == null ? "" : nbtBase64;
    }

    public static CargoEntry of(final String itemId, final int count)
    {
        return new CargoEntry(itemId, count, "");
    }

    public static CargoEntry of(final String itemId, final int count, final String nbtBase64)
    {
        return new CargoEntry(itemId, count, nbtBase64);
    }

    public boolean sameItem(final CargoEntry other)
    {
        return Objects.equals(itemId, other.itemId) && Objects.equals(nbtBase64, other.nbtBase64);
    }

    /** Soma contagens de linhas equivalentes, preservando a ordem de primeira aparição. */
    public static java.util.List<CargoEntry> merge(final java.util.List<CargoEntry> entries)
    {
        final java.util.List<CargoEntry> result = new java.util.ArrayList<>();
        for (final CargoEntry entry : entries)
        {
            boolean merged = false;
            for (int i = 0; i < result.size(); i++)
            {
                final CargoEntry existing = result.get(i);
                if (existing.sameItem(entry))
                {
                    result.set(i, new CargoEntry(existing.itemId, Math.addExact(existing.count, entry.count), existing.nbtBase64));
                    merged = true;
                    break;
                }
            }
            if (!merged)
            {
                result.add(entry);
            }
        }
        return java.util.List.copyOf(result);
    }

    public static int totalCount(final java.util.List<CargoEntry> entries)
    {
        int total = 0;
        for (final CargoEntry entry : entries)
        {
            total = Math.addExact(total, entry.count);
        }
        return total;
    }
}
