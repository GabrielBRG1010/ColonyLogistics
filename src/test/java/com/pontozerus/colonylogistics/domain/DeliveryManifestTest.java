package com.pontozerus.colonylogistics.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryManifestTest
{
    @Test
    void normalizesCargoAndRejectsSameColonyOrEmptyCargo()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest m = DeliveryManifest.builder(id, DeliveryKind.SEND, 1, 2, "minecraft:overworld",
                        List.of(CargoEntry.of("minecraft:oak_log", 4), CargoEntry.of("minecraft:oak_log", 6)))
                .build();
        assertEquals(List.of(CargoEntry.of("minecraft:oak_log", 10)), m.getCargo());
        assertEquals(10, m.getTotalItems());
        assertEquals(DeliveryState.PREPARING, m.getState());
        assertEquals("foot", m.getTransportModeId());
        assertFalse(m.isTerminal());

        assertThrows(IllegalArgumentException.class, () -> DeliveryManifest.builder(
                UUID.randomUUID(), DeliveryKind.SEND, 1, 1, "minecraft:overworld",
                List.of(CargoEntry.of("minecraft:stone", 1))).build());
        assertThrows(IllegalArgumentException.class, () -> DeliveryManifest.builder(
                UUID.randomUUID(), DeliveryKind.SEND, 1, 2, "minecraft:overworld", List.of()).build());
        assertThrows(IllegalArgumentException.class, () -> DeliveryManifest.builder(
                UUID.randomUUID(), DeliveryKind.SEND, 1, 2, " ",
                List.of(CargoEntry.of("minecraft:stone", 1))).build());
    }
}
