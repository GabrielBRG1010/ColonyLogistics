package com.pontozerus.colonylogistics.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WriteAheadPolicyTest
{
    private static final String DIM = "minecraft:overworld";
    private static final List<CargoEntry> CARGO = List.of(CargoEntry.of("minecraft:oak_log", 16));

    private static DeliveryManifest manifest(final UUID id, final DeliveryState state, final Integer courier)
    {
        return DeliveryManifest.builder(id, DeliveryKind.SEND, 1, 2, DIM, CARGO)
                .state(state)
                .courier(courier, courier == null ? null : courier + 1000)
                .timestamps(10L, 20L, 20L)
                .build();
    }

    private static CargoLedger.LedgerRecord record(final DeliveryManifest m, final CargoLedger.Custody custody)
    {
        return new CargoLedger.LedgerRecord(m.getId(), m.getKind(), m.getCargo(), custody, m.getUpdatedAt());
    }

    private static WriteAheadPolicy.Action decide(final String op,
                                                  final DeliveryManifest before, final CargoLedger.LedgerRecord beforeRec,
                                                  final DeliveryManifest after, final CargoLedger.LedgerRecord afterRec,
                                                  final List<CargoEntry> inFlight,
                                                  final List<CargoEntry> beforeEscrow, final List<CargoEntry> afterEscrow,
                                                  final boolean alreadyCommitted, final boolean anyUnknown,
                                                  final boolean matchesBefore, final boolean matchesAfter,
                                                  final boolean canRecoverInFlight)
    {
        return WriteAheadPolicy.decide(op, before, beforeRec, after, afterRec, inFlight, beforeEscrow, afterEscrow,
                alreadyCommitted, anyUnknown, matchesBefore, matchesAfter, canRecoverInFlight);
    }

    @Test
    void clearCourierCommitsEvenWithUnloadedChunks()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.RECOVERABLE, 7);
        final DeliveryManifest after = before.toBuilder().courier(null, null).build();
        assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                WriteAheadPolicy.OP_CLEAR_COURIER, before, record(before, CargoLedger.Custody.WITH_COURIER),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                CARGO, CARGO, false, true, false, false, false));
    }

    @Test
    void clearCourierCommitsWhenBeforeEqualsAfterAmbiguous()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.RETURNING, null);
        final DeliveryManifest after = before.toBuilder().deathPos(new RoutePoint(5, 64, 5)).build();
        assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                WriteAheadPolicy.OP_CLEAR_COURIER, before, record(before, CargoLedger.Custody.DELIVERED_TO_TARGET),
                after, record(after, CargoLedger.Custody.DELIVERED_TO_TARGET), List.of(),
                List.of(), List.of(), false, false, true, true, false));
    }

    @Test
    void createReserveCommitsWithNullBeforeAndUnknownChunks()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest after = manifest(id, DeliveryState.PREPARING, null);
        assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                WriteAheadPolicy.OP_CREATE_RESERVE, null, null,
                after, record(after, CargoLedger.Custody.HELD_AT_ORIGIN), List.of(),
                List.of(), List.of(), false, true, false, false, false));
    }

    @Test
    void allSevenNonPhysicalOpsCommitWithoutAnyPhysicalEvidence()
    {
        final List<String> ops = List.of(
                WriteAheadPolicy.OP_CREATE_RESERVE,
                WriteAheadPolicy.OP_CREATE_CLAIM,
                WriteAheadPolicy.OP_DISPATCH_PICKUP,
                WriteAheadPolicy.OP_CLEAR_COURIER,
                WriteAheadPolicy.OP_RECOVER_REASSIGN,
                WriteAheadPolicy.OP_COMPLETE_DONE,
                WriteAheadPolicy.OP_CANCEL_RELEASE);
        for (final String op : ops)
        {
            final UUID id = UUID.randomUUID();
            final DeliveryManifest before = manifest(id, DeliveryState.OUTBOUND, 3);
            final DeliveryManifest after = manifest(id, DeliveryState.PREPARING, null);
            assertTrue(WriteAheadPolicy.isKnownNonPhysicalOp(op), op);
            assertTrue(WriteAheadPolicy.isNonPhysicalMutation(op, List.of(), List.of(), List.of()), op);
            assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                    op, before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                    after, record(after, CargoLedger.Custody.HELD_AT_ORIGIN), List.of(),
                    List.of(), List.of(), false, true, false, false, false), op);
        }
    }

    @Test
    void physicalOpsAreNeverClassifiedAsNonPhysical()
    {
        final List<String> physicalOps = List.of(
                "DISPATCH_TO_COURIER", "DELIVER_TO_DEST", "PICKUP_FROM_DEST",
                "RETURN_PICKUP_TO_ORIGIN", "STASH_ORIGIN", "CANCEL_WITH_STASH");
        for (final String op : physicalOps)
        {
            assertFalse(WriteAheadPolicy.isKnownNonPhysicalOp(op), op);
            assertFalse(WriteAheadPolicy.isNonPhysicalMutation(op, List.of(), CARGO, CARGO), op);
            final UUID id = UUID.randomUUID();
            final DeliveryManifest before = manifest(id, DeliveryState.PREPARING, null);
            final DeliveryManifest after = manifest(id, DeliveryState.OUTBOUND, 5);
            assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                    op, before, record(before, CargoLedger.Custody.WITH_COURIER),
                    after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                    CARGO, CARGO, false, true, true, true, false), op);
        }
    }

    @Test
    void spoofedNonPhysicalOpWithEscrowDeltaOrInFlightDoesNotAutoCommit()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.OUTBOUND, 3);
        final DeliveryManifest after = before.toBuilder().courier(null, null).state(DeliveryState.RECOVERABLE).build();
        assertFalse(WriteAheadPolicy.isNonPhysicalMutation(
                WriteAheadPolicy.OP_CLEAR_COURIER, List.of(), List.of(), CARGO));
        assertFalse(WriteAheadPolicy.isNonPhysicalMutation(
                WriteAheadPolicy.OP_CLEAR_COURIER, CARGO, CARGO, CARGO));

        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                WriteAheadPolicy.OP_CLEAR_COURIER, before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                List.of(), CARGO, false, true, false, false, false));
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                WriteAheadPolicy.OP_CLEAR_COURIER, before, record(before, CargoLedger.Custody.WITH_COURIER),
                after, record(after, CargoLedger.Custody.WITH_COURIER), CARGO,
                CARGO, CARGO, false, true, false, false, true));
        assertFalse(WriteAheadPolicy.isKnownNonPhysicalOp(null));
    }

    @Test
    void cancelReleaseFromClaimedAtDestinationCommitsWithUnknownChunks()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = DeliveryManifest.builder(id, DeliveryKind.PICKUP, 1, 2, DIM, CARGO)
                .state(DeliveryState.PICKUP_TRAVEL).timestamps(1L, 2L, 2L).build();
        final DeliveryManifest after = DeliveryStateMachine.cancel(before, 3L).toBuilder().courier(null, null).build();
        assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                WriteAheadPolicy.OP_CANCEL_RELEASE, before, record(before, CargoLedger.Custody.CLAIMED_AT_DESTINATION),
                after, record(after, CargoLedger.Custody.RELEASED), List.of(),
                List.of(), List.of(), false, true, false, false, false));
    }

    @Test
    void alreadyCommittedCommitsPhysicalOpEvenWithUnknownChunks()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.PREPARING, null);
        final DeliveryManifest after = manifest(id, DeliveryState.OUTBOUND, 5);
        assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                "DISPATCH_TO_COURIER", before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                List.of(), CARGO, true, true, false, false, false));
    }

    @Test
    void physicalOpWithUnknownChunksNeverCommitsOnStaleMatchFlagsAlone()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.PREPARING, null);
        final DeliveryManifest after = manifest(id, DeliveryState.OUTBOUND, 5);
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                "DISPATCH_TO_COURIER", before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                List.of(), CARGO, false, true, true, true, true));
    }

    @Test
    void physicalOpMatchesAfterExclusivelyCommits()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.PREPARING, null);
        final DeliveryManifest after = manifest(id, DeliveryState.OUTBOUND, 5);
        assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                "DISPATCH_TO_COURIER", before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                List.of(), CARGO, false, false, false, true, false));
    }

    @Test
    void physicalOpMatchesBeforeExclusivelyRollsBack()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.PREPARING, null);
        final DeliveryManifest after = manifest(id, DeliveryState.OUTBOUND, 5);
        assertEquals(WriteAheadPolicy.Action.ROLLBACK, decide(
                "DISPATCH_TO_COURIER", before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                List.of(), CARGO, false, false, true, false, false));
    }

    @Test
    void physicalOpAmbiguousWithEscrowDeltaKeepsPending()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.OUTBOUND, 5);
        final DeliveryManifest after = manifest(id, DeliveryState.CANCELLED, null);
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                "CANCEL_WITH_STASH", before, record(before, CargoLedger.Custody.WITH_COURIER),
                after, record(after, CargoLedger.Custody.RELEASED), List.of(),
                CARGO, List.of(), false, false, true, true, false));
    }

    @Test
    void inFlightRecoveryOnlyWhenNeitherMatchesAndCallbackAvailable()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.OUTBOUND, 5);
        final DeliveryManifest after = before;
        assertEquals(WriteAheadPolicy.Action.RECOVER_IN_FLIGHT, decide(
                "DISPATCH_TO_COURIER", before, record(before, CargoLedger.Custody.WITH_COURIER),
                after, record(after, CargoLedger.Custody.WITH_COURIER), CARGO,
                List.of(), List.of(), false, false, false, false, true));
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                "DISPATCH_TO_COURIER", before, record(before, CargoLedger.Custody.WITH_COURIER),
                after, record(after, CargoLedger.Custody.WITH_COURIER), CARGO,
                List.of(), List.of(), false, false, false, false, false));
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                "DISPATCH_TO_COURIER", before, record(before, CargoLedger.Custody.WITH_COURIER),
                after, record(after, CargoLedger.Custody.WITH_COURIER), CARGO,
                List.of(), List.of(), false, true, false, false, true));
    }

    @Test
    void unknownOpNeverAutoCommitsWithoutPhysicalProof()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest before = manifest(id, DeliveryState.OUTBOUND, 5);
        final DeliveryManifest after = manifest(id, DeliveryState.OUTBOUND, null);
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                "TOTALLY_UNKNOWN_OP", before, record(before, CargoLedger.Custody.WITH_COURIER),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                CARGO, CARGO, false, true, true, true, true));
        // Evidência física exata continua sendo respeitada mesmo para op desconhecida.
        assertEquals(WriteAheadPolicy.Action.COMMIT, decide(
                "TOTALLY_UNKNOWN_OP", before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                List.of(), CARGO, false, false, false, true, false));
        assertEquals(WriteAheadPolicy.Action.ROLLBACK, decide(
                "TOTALLY_UNKNOWN_OP", before, record(before, CargoLedger.Custody.HELD_AT_ORIGIN),
                after, record(after, CargoLedger.Custody.WITH_COURIER), List.of(),
                List.of(), CARGO, false, false, true, false, false));
    }

    @Test
    void nullAfterOrNullAfterLedgerAlwaysKeepsPending()
    {
        final UUID id = UUID.randomUUID();
        final DeliveryManifest after = manifest(id, DeliveryState.PREPARING, null);
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                WriteAheadPolicy.OP_CLEAR_COURIER, null, null, null, null,
                List.of(), List.of(), List.of(), true, false, true, true, true));
        assertEquals(WriteAheadPolicy.Action.KEEP_PENDING, decide(
                WriteAheadPolicy.OP_CLEAR_COURIER, null, null, after, null,
                List.of(), List.of(), List.of(), true, false, true, true, true));
    }
}
