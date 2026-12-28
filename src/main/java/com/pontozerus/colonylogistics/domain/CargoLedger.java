package com.pontozerus.colonylogistics.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Contabilidade única de custódia da carga. Nenhum item pode ser movido fora das
 * transições deste serviço; é puro (sem Minecraft/Forge) para permitir prova por JUnit.
 * <p>
 * Invariante de conservação: para cada manifesto existe exatamente um estado de
 * custódia por vez, e a soma das unidades de carga nunca muda ao longo das transições.
 */
public final class CargoLedger
{
    /** Onde a carga está contabilmente (ou qual direito de coleta está ativo). */
    public enum Custody
    {
        /** SEND: carga retirada da origem e mantida em custódia do ledger até o colono assumir. */
        HELD_AT_ORIGIN,
        /** PICKUP: reserva sobre itens ainda na Warehouse de destino (não há custódia física ainda). */
        CLAIMED_AT_DESTINATION,
        /** Carga em poder do colono. */
        WITH_COURIER,
        /** Carga entregue no destino final da operação. */
        DELIVERED_TO_TARGET,
        /** Carga devolvida à Warehouse de origem (morte/cancelamento). */
        RETURNED_TO_SOURCE,
        /** Reserva/liberação concluída; nenhuma custódia ativa. */
        RELEASED
    }

    public record LedgerRecord(UUID manifestId, DeliveryKind kind, List<CargoEntry> cargo, Custody custody, long updatedAt)
    {
        public LedgerRecord
        {
            Objects.requireNonNull(manifestId, "manifestId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(custody, "custody");
            cargo = CargoEntry.merge(cargo);
            if (cargo.isEmpty())
            {
                throw new IllegalArgumentException("Registro de ledger sem carga");
            }
        }
    }

    private final Map<UUID, LedgerRecord> records = new HashMap<>();

    public LedgerRecord get(final UUID manifestId)
    {
        return records.get(manifestId);
    }

    public Map<UUID, LedgerRecord> snapshot()
    {
        return Collections.unmodifiableMap(new HashMap<>(records));
    }

    /** Registra a criação do manifesto (write-ahead: chamado antes de tocar em qualquer inventário). */
    public LedgerRecord reserve(final DeliveryManifest manifest, final long now)
    {
        Objects.requireNonNull(manifest, "manifest");
        if (records.containsKey(manifest.getId()))
        {
            throw new IllegalStateException("Manifesto duplicado no ledger: " + manifest.getId());
        }
        if (manifest.getState() != DeliveryState.PREPARING)
        {
            throw new IllegalStateException("Reserva exige estado PREPARING");
        }
        final Custody initial = manifest.getKind() == DeliveryKind.SEND
                ? Custody.HELD_AT_ORIGIN
                : Custody.CLAIMED_AT_DESTINATION;
        final LedgerRecord record = new LedgerRecord(manifest.getId(), manifest.getKind(),
                manifest.getCargo(), initial, now);
        records.put(manifest.getId(), record);
        return record;
    }

    /** Transfere custódia para o colono (SEND: retirada da origem; PICKUP: coleta no destino). */
    public LedgerRecord handOver(final UUID manifestId, final long now)
    {
        final LedgerRecord current = require(manifestId);
        final Set<Custody> allowed = current.kind() == DeliveryKind.SEND
                ? EnumSet.of(Custody.HELD_AT_ORIGIN, Custody.RETURNED_TO_SOURCE)
                : EnumSet.of(Custody.CLAIMED_AT_DESTINATION);
        requireCustody(current, allowed, "handOver");
        return replace(manifestId, current, Custody.WITH_COURIER, now);
    }

    /** Confirma entrega física no destino final da operação. */
    public LedgerRecord deliver(final UUID manifestId, final long now)
    {
        final LedgerRecord current = require(manifestId);
        requireCustody(current, EnumSet.of(Custody.WITH_COURIER), "deliver");
        return replace(manifestId, current, Custody.DELIVERED_TO_TARGET, now);
    }

    /** Morte do colono / recuperação: carga volta à Warehouse de origem sem drop livre. */
    public LedgerRecord stashInOrigin(final UUID manifestId, final long now)
    {
        final LedgerRecord current = require(manifestId);
        requireCustody(current, EnumSet.of(Custody.WITH_COURIER, Custody.HELD_AT_ORIGIN), "stashInOrigin");
        return replace(manifestId, current, Custody.RETURNED_TO_SOURCE, now);
    }

    /** Cancelamento antes da entrega final: libera reserva e devolve carga à origem. */
    public LedgerRecord release(final UUID manifestId, final long now)
    {
        final LedgerRecord current = require(manifestId);
        requireCustody(current, EnumSet.of(
                Custody.HELD_AT_ORIGIN, Custody.CLAIMED_AT_DESTINATION, Custody.RETURNED_TO_SOURCE), "release");
        return replace(manifestId, current, Custody.RELEASED, now);
    }

    /**
     * Cancelamento com o colono ainda carregando a carga: recolhe a carga à Warehouse
     * de origem e libera a reserva em uma única operação atômica (A3-11).
     */
    public LedgerRecord cancelWithStash(final UUID manifestId, final long now)
    {
        final LedgerRecord current = require(manifestId);
        if (current.custody() == Custody.WITH_COURIER)
        {
            replace(manifestId, current, Custody.RETURNED_TO_SOURCE, now);
        }
        return release(manifestId, now);
    }

    /**
     * Reconciliação no boot: compara manifestos, registros persistidos e contagem física
     * por manifesto. Retorna lista de discrepâncias (vazia = consistente).
     */
    public List<String> reconcileOnBoot(final Collection<DeliveryManifest> manifests,
                                        final Collection<LedgerRecord> savedRecords,
                                        final Map<UUID, List<CargoEntry>> physicalCargo)
    {
        final Map<UUID, List<CargoEntry>> derivedExpected = new HashMap<>();
        for (final DeliveryManifest m : manifests)
        {
            final boolean physicalExpected = m.getKind() == DeliveryKind.PICKUP
                    || m.getState().isBeforeFinalDelivery();
            derivedExpected.put(m.getId(), physicalExpected ? m.getCargo() : List.of());
        }
        return reconcileWithExpected(manifests, savedRecords, derivedExpected, physicalCargo);
    }

    /** Reconciliação com expectativa física calculada por localização/dimensão (ver storage.DeliverySavedData). */
    public List<String> reconcileWithExpected(final Collection<DeliveryManifest> manifests,
                                              final Collection<LedgerRecord> savedRecords,
                                              final Map<UUID, List<CargoEntry>> expectedPhysical,
                                              final Map<UUID, List<CargoEntry>> observedPhysical)
    {
        final List<String> issues = new ArrayList<>();
        final Map<UUID, DeliveryManifest> byId = new HashMap<>();
        for (final DeliveryManifest m : manifests)
        {
            if (byId.put(m.getId(), m) != null)
            {
                issues.add("Manifesto duplicado: " + m.getId());
            }
        }
        final Map<UUID, LedgerRecord> ledgerById = new HashMap<>();
        for (final LedgerRecord r : savedRecords)
        {
            if (ledgerById.put(r.manifestId(), r) != null)
            {
                issues.add("Registro de ledger duplicado: " + r.manifestId());
            }
            if (!byId.containsKey(r.manifestId()))
            {
                issues.add("Registro de ledger órfão: " + r.manifestId());
            }
        }
        for (final DeliveryManifest m : manifests)
        {
            final LedgerRecord r = ledgerById.get(m.getId());
            if (r == null)
            {
                issues.add("Manifesto sem registro de ledger: " + m.getId());
                continue;
            }
            if (r.kind() != m.getKind())
            {
                issues.add("Kind divergente entre manifesto e ledger: " + m.getId());
            }
            if (!CargoEntry.merge(r.cargo()).equals(CargoEntry.merge(m.getCargo())))
            {
                issues.add("Carga divergente entre manifesto e ledger: " + m.getId());
            }
            if (m.getState() == DeliveryState.DONE && r.custody() != Custody.DELIVERED_TO_TARGET)
            {
                issues.add("DONE sem custódia entregue: " + m.getId());
            }
            if ((m.getState() == DeliveryState.CANCELLED || m.getState() == DeliveryState.FAILED)
                    && r.custody() != Custody.RELEASED && r.custody() != Custody.RETURNED_TO_SOURCE)
            {
                issues.add("Manifesto encerrado sem liberação de carga: " + m.getId());
            }
            final List<CargoEntry> expected = CargoEntry.merge(expectedPhysical.getOrDefault(m.getId(), List.of()));
            if (!expectedPhysical.containsKey(m.getId()))
            {
                continue; // sem observação física confiável: não afirmar consistência
            }
            final List<CargoEntry> actual = CargoEntry.merge(observedPhysical.getOrDefault(m.getId(), List.of()));
            if (!expected.equals(actual))
            {
                issues.add("Divergência de carga física para " + m.getId()
                        + " (esperado " + expected + ", encontrado " + actual + ")");
            }
        }
        return issues;
    }

    /** Restaura o ledger a partir de registros validados no boot (sem duplicar IDs). */
    public void restore(final Collection<LedgerRecord> savedRecords)
    {
        records.clear();
        for (final LedgerRecord r : savedRecords)
        {
            if (records.put(r.manifestId(), r) != null)
            {
                throw new IllegalStateException("Registro duplicado ao restaurar: " + r.manifestId());
            }
        }
    }

    private LedgerRecord require(final UUID manifestId)
    {
        final LedgerRecord r = records.get(manifestId);
        if (r == null)
        {
            throw new IllegalStateException("Manifesto não registrado no ledger: " + manifestId);
        }
        return r;
    }

    private static void requireCustody(final LedgerRecord record, final Set<Custody> allowed, final String op)
    {
        if (!allowed.contains(record.custody()))
        {
            throw new IllegalStateException("Operação " + op + " inválida na custódia " + record.custody()
                    + " (manifesto " + record.manifestId() + ")");
        }
    }

    private LedgerRecord replace(final UUID manifestId, final LedgerRecord current, final Custody next, final long now)
    {
        final LedgerRecord updated = new LedgerRecord(manifestId, current.kind(), current.cargo(), next, now);
        records.put(manifestId, updated);
        return updated;
    }
}
