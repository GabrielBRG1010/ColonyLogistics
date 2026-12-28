package com.pontozerus.colonylogistics.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryStateMachineTest
{
    private static DeliveryManifest manifest(final DeliveryKind kind, final DeliveryState state)
    {
        return DeliveryManifest.builder(UUID.randomUUID(), kind, 1, 2, "minecraft:overworld",
                        List.of(CargoEntry.of("minecraft:oak_log", 16)))
                .state(state)
                .timestamps(100L, 100L, 100L)
                .build();
    }

    @Test
    void fullSendLifecycleIsValid()
    {
        DeliveryManifest m = manifest(DeliveryKind.SEND, DeliveryState.PREPARING);
        m = DeliveryStateMachine.transition(m, DeliveryState.OUTBOUND, 101L);
        assertEquals(DeliveryState.OUTBOUND, m.getState());
        final DeliveryManifest delivering = DeliveryStateMachine.transition(m, DeliveryState.DELIVERING, 102L);
        final DeliveryManifest returning = DeliveryStateMachine.transition(delivering, DeliveryState.RETURNING, 103L);
        final DeliveryManifest done = DeliveryStateMachine.transition(returning, DeliveryState.DONE, 104L);
        assertTrue(done.isTerminal());
        assertThrows(IllegalStateException.class, () -> DeliveryStateMachine.cancel(done, 105L));
        assertThrows(IllegalStateException.class, () -> DeliveryStateMachine.transition(done, DeliveryState.PREPARING, 106L));
    }

    @Test
    void fullPickupLifecycleIsValid()
    {
        DeliveryManifest m = manifest(DeliveryKind.PICKUP, DeliveryState.PREPARING);
        m = DeliveryStateMachine.transition(m, DeliveryState.PICKUP_TRAVEL, 101L);
        m = DeliveryStateMachine.transition(m, DeliveryState.DELIVERING, 102L);
        m = DeliveryStateMachine.transition(m, DeliveryState.RETURNING, 103L);
        m = DeliveryStateMachine.transition(m, DeliveryState.DONE, 104L);
        assertEquals(DeliveryState.DONE, m.getState());
    }

    @Test
    void cancelAllowedBeforeFinalDeliveryAndIdempotent()
    {
        for (final DeliveryState state : List.of(DeliveryState.PREPARING, DeliveryState.OUTBOUND,
                DeliveryState.PICKUP_TRAVEL, DeliveryState.DELIVERING, DeliveryState.RECOVERABLE))
        {
            final DeliveryManifest cancelled = DeliveryStateMachine.cancel(manifest(DeliveryKind.SEND, state), 200L);
            assertEquals(DeliveryState.CANCELLED, cancelled.getState());
            assertSame(cancelled, DeliveryStateMachine.cancel(cancelled, 201L));
        }
        assertThrows(IllegalStateException.class,
                () -> DeliveryStateMachine.cancel(manifest(DeliveryKind.SEND, DeliveryState.RETURNING), 200L));
    }

    @Test
    void courierDeathDuringDeliveryIsRecoverableAndClearsCourier()
    {
        final DeliveryManifest outbound = manifest(DeliveryKind.SEND, DeliveryState.OUTBOUND)
                .toBuilder().courier(7, 77).build();
        final DeliveryManifest dead = DeliveryStateMachine.onCourierDeath(outbound, new RoutePoint(10, 64, -5), 300L);
        assertEquals(DeliveryState.RECOVERABLE, dead.getState());
        assertNull(dead.getCourierCitizenId());
        assertNull(dead.getCourierEntityId());
        assertEquals(new RoutePoint(10, 64, -5), dead.getDeathPos());
        assertEquals("courier_died", dead.getLastError());
        assertEquals(DeliveryState.PREPARING, DeliveryStateMachine.transition(dead, DeliveryState.PREPARING, 301L).getState());
    }

    @Test
    void courierDeathAfterDeliveryDoesNotRecoverCargo()
    {
        final DeliveryManifest returning = manifest(DeliveryKind.SEND, DeliveryState.RETURNING)
                .toBuilder().courier(7, 77).build();
        final DeliveryManifest dead = DeliveryStateMachine.onCourierDeath(returning, new RoutePoint(1, 64, 1), 300L);
        assertEquals(DeliveryState.RETURNING, dead.getState());
        assertEquals("courier_died_after_delivery", dead.getLastError());
    }

    @Test
    void rejectsInvalidTransitions()
    {
        assertFalse(DeliveryStateMachine.canTransition(DeliveryState.DONE, DeliveryState.OUTBOUND));
        assertFalse(DeliveryStateMachine.canTransition(DeliveryState.PREPARING, DeliveryState.RETURNING));
        assertTrue(DeliveryStateMachine.canTransition(DeliveryState.OUTBOUND, DeliveryState.OUTBOUND));
        final DeliveryManifest outbound = manifest(DeliveryKind.SEND, DeliveryState.OUTBOUND);
        assertSame(outbound, DeliveryStateMachine.transition(outbound, DeliveryState.OUTBOUND, 1L));
    }
}
