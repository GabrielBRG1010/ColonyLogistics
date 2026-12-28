package com.pontozerus.colonylogistics.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CargoLedgerTest
{
    private static DeliveryManifest send(final UUID id, final DeliveryState state)
    {
        return DeliveryManifest.builder(id, DeliveryKind.SEND, 1, 2, "minecraft:overworld",
                        List.of(CargoEntry.of("minecraft:oak_log", 16), CargoEntry.of("minecraft:iron_ingot", 4)))
                .state(state)
                .build();
    }

    @Test
    void sendLifecycleConservesCargoWithoutDuplication()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest m = send(id, DeliveryState.PREPARING);
        final CargoLedger ledger = new CargoLedger();
        assertEquals(CargoLedger.Custody.HELD_AT_ORIGIN, ledger.reserve(m, 1L).custody());
        assertThrows(IllegalStateException.class, () -> ledger.reserve(m, 2L));
        assertEquals(CargoLedger.Custody.WITH_COURIER, ledger.handOver(id, 3L).custody());
        assertEquals(20, CargoEntry.totalCount(ledger.get(id).cargo()));
        assertEquals(CargoLedger.Custody.DELIVERED_TO_TARGET, ledger.deliver(id, 4L).custody());
        assertThrows(IllegalStateException.class, () -> ledger.stashInOrigin(id, 5L));
        assertThrows(IllegalStateException.class, () -> ledger.release(id, 5L));
    }

    @Test
    void deathStashesCargoAndRetryCanReassignWithoutDuplicating()
    {
        final UUID id = UUID.randomUUID();
        final CargoLedger ledger = new CargoLedger();
        ledger.reserve(send(id, DeliveryState.PREPARING), 1L);
        ledger.handOver(id, 2L);
        assertEquals(CargoLedger.Custody.RETURNED_TO_SOURCE, ledger.stashInOrigin(id, 3L).custody());
        assertEquals(CargoLedger.Custody.WITH_COURIER, ledger.handOver(id, 4L).custody());
        assertEquals(CargoLedger.Custody.DELIVERED_TO_TARGET, ledger.deliver(id, 5L).custody());
        assertEquals(20, CargoEntry.totalCount(ledger.get(id).cargo()));
    }

    @Test
    void cancelReleasesReservedCargo()
    {
        final UUID id = UUID.randomUUID();
        final CargoLedger ledger = new CargoLedger();
        ledger.reserve(send(id, DeliveryState.PREPARING), 1L);
        assertEquals(CargoLedger.Custody.RELEASED, ledger.release(id, 2L).custody());
        assertThrows(IllegalStateException.class, () -> ledger.handOver(id, 3L));
    }

    @Test
    void pickupClaimsDestinationCargoBeforeCollecting()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest pickup = DeliveryManifest.builder(id, DeliveryKind.PICKUP, 1, 2,
                        "minecraft:overworld", List.of(CargoEntry.of("minecraft:stone", 32)))
                .state(DeliveryState.PREPARING).build();
        final CargoLedger ledger = new CargoLedger();
        assertEquals(CargoLedger.Custody.CLAIMED_AT_DESTINATION, ledger.reserve(pickup, 1L).custody());
        assertEquals(CargoLedger.Custody.WITH_COURIER, ledger.handOver(id, 2L).custody());
        assertEquals(CargoLedger.Custody.DELIVERED_TO_TARGET, ledger.deliver(id, 3L).custody());
    }

    @Test
    void bootReconciliationDetectsMissingOrExtraCargo()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest m = send(id, DeliveryState.OUTBOUND);
        final CargoLedger ledger = new CargoLedger();
        final CargoLedger.LedgerRecord record = new CargoLedger.LedgerRecord(id, DeliveryKind.SEND,
                m.getCargo(), CargoLedger.Custody.WITH_COURIER, 10L);
        final Map<UUID, List<CargoEntry>> physical = Map.of(id, List.of(CargoEntry.of("minecraft:oak_log", 15)));
        final List<String> issues = ledger.reconcileOnBoot(List.of(m), List.of(record), physical);
        assertEquals(1, issues.size());
        assertTrue(issues.get(0).contains("Divergência de carga física"));

        ledger.restore(List.of(record));
        assertEquals(CargoLedger.Custody.WITH_COURIER, ledger.get(id).custody());
        assertTrue(ledger.reconcileOnBoot(List.of(m), List.of(record),
                Map.of(id, m.getCargo())).isEmpty());
    }
}
