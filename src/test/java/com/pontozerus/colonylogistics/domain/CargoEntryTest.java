package com.pontozerus.colonylogistics.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CargoEntryTest
{
    @Test
    void mergesEqualItemsAndKeepsDistinctNbtSeparate()
    {
        final List<CargoEntry> merged = CargoEntry.merge(List.of(
                CargoEntry.of("minecraft:oak_log", 12),
                CargoEntry.of("minecraft:oak_log", 8),
                CargoEntry.of("minecraft:oak_log", 3, "QQ=="),
                CargoEntry.of("minecraft:oak_planks", 4)));

        assertEquals(List.of(
                CargoEntry.of("minecraft:oak_log", 20),
                CargoEntry.of("minecraft:oak_log", 3, "QQ=="),
                CargoEntry.of("minecraft:oak_planks", 4)), merged);
        assertEquals(27, CargoEntry.totalCount(merged));
    }

    @Test
    void normalizesNullNbtAndRejectsInvalidCounts()
    {
        assertEquals(CargoEntry.of("minecraft:stone", 1), CargoEntry.of("minecraft:stone", 1, null));
        assertThrows(IllegalArgumentException.class, () -> CargoEntry.of("minecraft:stone", 0));
        assertThrows(IllegalArgumentException.class, () -> CargoEntry.of("  ", 1));
    }

    @Test
    void detectsOverflowInsteadOfWrapping()
    {
        final List<CargoEntry> huge = List.of(
                CargoEntry.of("minecraft:stone", Integer.MAX_VALUE),
                CargoEntry.of("minecraft:stone", 1));
        assertThrows(ArithmeticException.class, () -> CargoEntry.merge(huge));
    }
}
