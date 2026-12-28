package com.pontozerus.colonylogistics.storage;

import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.domain.DeliveryKind;
import com.pontozerus.colonylogistics.domain.DeliveryManifest;
import com.pontozerus.colonylogistics.domain.DeliveryState;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ManifestSerializerTest
{
    @Test
    void manifestRoundTripPreservesAllFields()
    {
        final DeliveryManifest m = DeliveryManifest.builder(UUID.randomUUID(), DeliveryKind.SEND, 1, 2,
                        "minecraft:overworld", List.of(CargoEntry.of("minecraft:oak_log", 64), CargoEntry.of("minecraft:iron_ingot", 12)))
                .state(DeliveryState.OUTBOUND)
                .courier(7, 77)
                .waypoints(List.of(new RoutePoint(8, 64, 0), new RoutePoint(16, 65, 4)))
                .activeLegIndex(1)
                .timestamps(10L, 20L, 15L)
                .deathPos(new RoutePoint(3, 64, 3))
                .lastError("recovered")
                .build();

        final DeliveryManifest decoded = ManifestSerializer.decode(ManifestSerializer.encode(m));
        assertEquals(m, decoded);
        assertEquals(m.getCargo(), decoded.getCargo());
        assertEquals(m.getWaypoints(), decoded.getWaypoints());
        assertEquals(m.getDeathPos(), decoded.getDeathPos());
        assertEquals(m.getLastError(), decoded.getLastError());
    }

    @Test
    void nbtBase64IsCanonicalRegardlessOfKeyOrder()
    {
        final CompoundTag a = new CompoundTag();
        a.putString("z", "last");
        a.putString("a", "first");
        final CompoundTag b = new CompoundTag();
        b.putString("a", "first");
        b.putString("z", "last");
        assertEquals(ManifestSerializer.encodeNbt(a), ManifestSerializer.encodeNbt(b));
        assertEquals(a, ManifestSerializer.decodeNbt(ManifestSerializer.encodeNbt(a)));
    }

    @Test
    void splitsCargoCountIntoValidStackSizes()
    {
        assertEquals(List.of(64, 32), ManifestSerializer.splitCounts(96, 64));
        assertEquals(List.of(64, 64), ManifestSerializer.splitCounts(128, 64));
        assertEquals(List.of(7), ManifestSerializer.splitCounts(7, 64));
        assertThrows(IllegalArgumentException.class, () -> ManifestSerializer.splitCounts(1, 0));
    }

    @Test
    void rejectsCorruptedEntriesAtDecode()
    {
        final DeliveryManifest valid = DeliveryManifest.builder(UUID.randomUUID(), DeliveryKind.SEND, 1, 2,
                        "minecraft:overworld", List.of(CargoEntry.of("minecraft:oak_log", 4)))
                .build();
        final CompoundTag tag = ManifestSerializer.encode(valid);
        ((CompoundTag) tag.getList("cargo", 10).get(0)).putString("nbt", "!!!not-base64!!!");
        assertThrows(IllegalArgumentException.class, () -> ManifestSerializer.decode(tag));

        assertThrows(IllegalArgumentException.class, () -> ManifestSerializer.validateEntry(
                new CargoEntry("not a resource location", 1, "")));
    }

    @Test
    void physicalCargoMatchesOnlyExactDimensionAndLocation()
    {
        final CargoEntry cargo = CargoEntry.of("minecraft:oak_log", 16);
        final PhysicalCargo origin = PhysicalCargo.of("minecraft:overworld",
                PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE, new RoutePoint(0, 64, 0), List.of(cargo));
        assertTrue(origin.matches("minecraft:overworld", PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                new RoutePoint(0, 64, 0), List.of(cargo)));
        assertFalse(origin.matches("minecraft:overworld", PhysicalCargo.CargoLocation.DEST_WAREHOUSE,
                new RoutePoint(0, 64, 0), List.of(cargo)));
        assertFalse(origin.matches("minecraft:the_nether", PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                new RoutePoint(0, 64, 0), List.of(cargo)));
        assertFalse(PhysicalCargo.unknown("minecraft:overworld", PhysicalCargo.CargoLocation.COURIER)
                .matches("minecraft:overworld", PhysicalCargo.CargoLocation.COURIER, null, List.of(cargo)));
    }
}
