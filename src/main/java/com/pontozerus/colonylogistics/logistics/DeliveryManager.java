package com.pontozerus.colonylogistics.logistics;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.pontozerus.colonylogistics.config.ColonyLogisticsConfig;
import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.domain.CargoLedger;
import com.pontozerus.colonylogistics.domain.DeliveryHistoryEntry;
import com.pontozerus.colonylogistics.domain.DeliveryKind;
import com.pontozerus.colonylogistics.domain.DeliveryManifest;
import com.pontozerus.colonylogistics.domain.DeliveryState;
import com.pontozerus.colonylogistics.domain.DeliveryStateMachine;
import com.pontozerus.colonylogistics.domain.RoutePlan;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import com.pontozerus.colonylogistics.integration.ColonyAccess;
import com.pontozerus.colonylogistics.integration.CourierAiSuspension;
import com.pontozerus.colonylogistics.integration.CourierSelection;
import com.pontozerus.colonylogistics.integration.NavigationBridge;
import com.pontozerus.colonylogistics.integration.WarehouseInventory;
import com.pontozerus.colonylogistics.network.ColonyLogisticsNetwork;
import com.pontozerus.colonylogistics.network.CourierHighlightMessage;
import com.pontozerus.colonylogistics.storage.DeliverySavedData;
import com.pontozerus.colonylogistics.storage.ManifestSerializer;
import com.pontozerus.colonylogistics.storage.PhysicalCargo;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Coordenador de entregas por dimensão. Toda movimentação física de carga passa por
 * {@link #transact}, que persiste um write-ahead durável ANTES de tocar em inventários,
 * confirma o commit somente após a mutação física e reverte em caso de falha.
 * <p>
 * Nenhuma mutação de TE é forçada em chunk descarregado: nesse caso a rota avança por
 * {@link ChunkPolicy#SIMULATED_ADVANCE} e a mutação fica registrada como pendência.
 */
public final class DeliveryManager
{
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<String, DeliveryManager> INSTANCES = new HashMap<>();
    private static final TransportMode FOOT = FootTransportMode.INSTANCE;

    private static final String OP_CREATE_RESERVE = "CREATE_RESERVE";
    private static final String OP_CREATE_CLAIM = "CREATE_CLAIM";
    private static final String OP_DISPATCH_TO_COURIER = "DISPATCH_TO_COURIER";
    private static final String OP_DISPATCH_PICKUP = "DISPATCH_PICKUP";
    private static final String OP_DELIVER_TO_DEST = "DELIVER_TO_DEST";
    private static final String OP_PICKUP_FROM_DEST = "PICKUP_FROM_DEST";
    private static final String OP_RETURN_PICKUP_TO_ORIGIN = "RETURN_PICKUP_TO_ORIGIN";
    private static final String OP_STASH_ORIGIN = "STASH_ORIGIN";
    private static final String OP_CANCEL_WITH_STASH = "CANCEL_WITH_STASH";
    private static final String OP_CANCEL_RELEASE = "CANCEL_RELEASE";
    private static final String OP_RECOVER_REASSIGN = "RECOVER_REASSIGN";
    private static final String OP_COMPLETE_DONE = "COMPLETE_DONE";
    private static final String OP_CLEAR_COURIER = "CLEAR_COURIER";

    private static final long STUCK_TICKS = 1200L;
    private static final long REDISPATCH_TICKS = 80L;
    private static final long WAIT_LOG_INTERVAL_TICKS = 400L;
    private static final long WA_RETRY_INTERVAL_TICKS = 100L;
    private static final double MOVE_ANCHOR_DIST_SQR = 1.5D * 1.5D;

    private final ServerLevel level;
    private final DeliverySavedData data;
    private final CargoLedger ledger = new CargoLedger();
    private final Map<UUID, Long> lastDispatchTick = new HashMap<>();
    private final Map<UUID, Integer> stuckRetries = new HashMap<>();
    private final Map<UUID, Double> simulatedProgress = new HashMap<>();
    private final Map<UUID, RoutePoint> simulatedFrom = new HashMap<>();
    private final Map<UUID, Vec3> lastKnownPos = new HashMap<>();
    private final Map<UUID, Long> lastMoveTick = new HashMap<>();
    private final Map<UUID, Long> lastWaitLogTick = new HashMap<>();
    private final Map<UUID, UUID> lastCourierEntityUuid = new HashMap<>();
    private long lastWaRetryTick = -WA_RETRY_INTERVAL_TICKS;

    private DeliveryManager(final ServerLevel level)
    {
        this.level = level;
        this.data = level.getDataStorage().computeIfAbsent(
                tag -> DeliverySavedData.load(level, tag),
                () -> DeliverySavedData.create(level),
                DeliverySavedData.NAME);
        this.ledger.restore(data.getLedgerRecords());
        final List<String> issues = this.data.reconcileOnBoot(observeAll(), this::recoverInFlight);
        this.ledger.restore(data.getLedgerRecords());
        if (!issues.isEmpty())
        {
            LOGGER.error("ColonyLogistics [{}] iniciado com {} alerta(s) de reconciliação",
                    dimensionKey(level), issues.size());
        }
    }

    public static DeliveryManager get(final ServerLevel level)
    {
        return INSTANCES.computeIfAbsent(dimensionKey(level), k -> new DeliveryManager(level));
    }

    public static void clear()
    {
        INSTANCES.clear();
        CourierAiSuspension.clearAll();
    }

    /**
     * Indica se o cidadão (identificado por colônia + citizenId, pois citizenId repete entre colônias)
     * é estafeta alocado a algum manifesto não terminal deste manager.
     */
    public boolean isActiveCourier(final int colonyId, final int citizenId)
    {
        for (final DeliveryManifest m : new ArrayList<>(data.getManifests()))
        {
            if (!m.isTerminal() && m.getOriginColonyId() == colonyId
                    && m.getCourierCitizenId() != null && m.getCourierCitizenId() == citizenId)
            {
                return true;
            }
        }
        return false;
    }

    private void clearTracking(final UUID id)
    {
        lastDispatchTick.remove(id);
        stuckRetries.remove(id);
        simulatedProgress.remove(id);
        simulatedFrom.remove(id);
        lastKnownPos.remove(id);
        lastMoveTick.remove(id);
        lastWaitLogTick.remove(id);
        lastCourierEntityUuid.remove(id);
    }

    private void logWaitingThrottled(final UUID manifestId, final long now, final String message, final Object... args)
    {
        final Long last = lastWaitLogTick.get(manifestId);
        if (last != null && now - last < WAIT_LOG_INTERVAL_TICKS)
        {
            return;
        }
        lastWaitLogTick.put(manifestId, now);
        LOGGER.warn(message, args);
    }

    /** IDs de estafetas ocupados NA colônia de origem indicada (citizenId não é único entre colônias). */
    private Set<Integer> occupiedCourierIds(final int originColonyId, final UUID ignoreManifestId)
    {
        final Set<Integer> ids = new HashSet<>();
        for (final DeliveryManifest m : data.getManifests())
        {
            if (!m.isTerminal() && m.getOriginColonyId() == originColonyId && m.getCourierCitizenId() != null
                    && (ignoreManifestId == null || !ignoreManifestId.equals(m.getId())))
            {
                ids.add(m.getCourierCitizenId());
            }
        }
        return ids;
    }

    private static String dimensionKey(final ServerLevel level)
    {
        return level.dimension().location().toString();
    }

    public Collection<DeliveryManifest> getManifests()
    {
        return data.getManifests();
    }

    public DeliveryManifest getManifest(final UUID id)
    {
        return data.getManifest(id);
    }

    public List<String> getBootIssues()
    {
        return data.getBootIssues();
    }

    /** Histórico durável de itens efetivamente enviados/recebidos. */
    public List<DeliveryHistoryEntry> getHistory()
    {
        return data.getHistory();
    }

    private void recordDeliveredHistory(final DeliveryManifest m, final long now)
    {
        final List<DeliveryHistoryEntry> entries = new ArrayList<>();
        for (final CargoEntry cargo : m.getCargo())
        {
            entries.add(new DeliveryHistoryEntry(m.getId(), m.getKind(), DeliveryState.DONE,
                    m.getOriginColonyId(), m.getDestColonyId(), cargo.itemId(), cargo.count(), now));
        }
        data.recordHistory(entries);
    }

    public boolean hasPendingWriteAhead()
    {
        return data.hasPendingWriteAhead();
    }

    public String describe(final DeliveryManifest m)
    {
        final CargoLedger.LedgerRecord r = ledger.get(m.getId());
        return String.format("[%s] %s %d->%s %s | %s | %s | %d itens | colono=%s | erro=%s",
                m.getId().toString().substring(0, 8),
                m.getKind(),
                m.getOriginColonyId(),
                m.getDestColonyId(),
                m.getDimension(),
                m.getState(),
                r == null ? "SEM_LEDGER" : r.custody(),
                m.getTotalItems(),
                m.getCourierCitizenId(),
                m.getLastError().isEmpty() ? "-" : m.getLastError());
    }

    // -------------------------------------------------------------------------
    // Criação de manifestos (Fase 1 MVP: SEND; PICKUP preparado para Fase 2)
    // -------------------------------------------------------------------------

    public DeliveryManifest createSend(final int originColonyId, final int destColonyId, final List<CargoEntry> cargo)
    {
        requireCargo(cargo);
        if (originColonyId == destColonyId)
        {
            throw new IllegalArgumentException("Colônia de origem e destino não podem ser iguais");
        }
        final IColony origin = requireColony(originColonyId);
        final IColony dest = requireColony(destColonyId);
        final RoutePoint originPos = requireOriginPos(origin);
        final RoutePoint destPos = requireDestPos(dest);
        final WarehouseInventory originInv = new WarehouseInventory(level, origin);
        if (!originInv.isLoaded())
        {
            throw new IllegalStateException("Warehouse de origem descarregada; carregue o chunk antes de enviar");
        }
        if (!originInv.contains(cargo))
        {
            throw new IllegalStateException("Warehouse de origem não possui a carga completa");
        }
        final long now = level.getGameTime();
        final UUID id = UUID.randomUUID();
        final DeliveryManifest preparing = DeliveryManifest.builder(id, DeliveryKind.SEND,
                        originColonyId, destColonyId, dimensionKey(level), cargo)
                .waypoints(WaypointService.select(origin, originPos, destPos))
                .transportModeId(FOOT.id())
                .timestamps(now, now, now)
                .build();

        final ICitizenData courier = CourierSelection.requireDeliveryman(origin, occupiedCourierIds(originColonyId, null));
        if (!suspendCourier(courier))
        {
            throw new IllegalStateException("Não foi possível reservar a IA do estafeta " + courier.getId());
        }
        try
        {
            // Tx1: reserva durável antes de qualquer extração (carga permanece na origem)
            final DeliveryManifest reserved = transact(OP_CREATE_RESERVE, null, null, preparing,
                    CargoLedger.Custody.HELD_AT_ORIGIN, List.of(), () -> {});
            // Tx2: carga sai da Warehouse e entra no escrow durável do manifesto
            final DeliveryManifest outbound = transitToCourier(reserved, origin, courier, DeliveryState.OUTBOUND,
                    CargoLedger.Custody.HELD_AT_ORIGIN);
            clearTracking(id);
            dispatchLeg(outbound, courier, originPos, destPos, now);
            LOGGER.info("ColonyLogistics: manifesto {} criado (SEND {} -> {}, {} itens, colono {})",
                    id, originColonyId, destColonyId, reserved.getTotalItems(), courier.getId());
            return outbound;
        }
        catch (final RuntimeException e)
        {
            restoreCourier(courier);
            clearTracking(id);
            throw e;
        }
    }

    public DeliveryManifest createPickup(final int originColonyId, final int destColonyId, final List<CargoEntry> cargo)
    {
        requireCargo(cargo);
        if (originColonyId == destColonyId)
        {
            throw new IllegalArgumentException("Colônia de origem e destino não podem ser iguais");
        }
        final IColony origin = requireColony(originColonyId);
        final IColony dest = requireColony(destColonyId);
        final RoutePoint originPos = requireOriginPos(origin);
        final RoutePoint destPos = requireDestPos(dest);
        final WarehouseInventory destInv = new WarehouseInventory(level, dest);
        if (!destInv.isLoaded() || !destInv.contains(cargo))
        {
            throw new IllegalStateException("Warehouse de destino descarregada ou sem a carga solicitada");
        }
        final long now = level.getGameTime();
        final UUID id = UUID.randomUUID();
        final DeliveryManifest preparing = DeliveryManifest.builder(id, DeliveryKind.PICKUP,
                        originColonyId, destColonyId, dimensionKey(level), cargo)
                .waypoints(WaypointService.select(origin, originPos, destPos))
                .transportModeId(FOOT.id())
                .timestamps(now, now, now)
                .build();

        final ICitizenData courier = CourierSelection.requireDeliveryman(origin, occupiedCourierIds(originColonyId, null));
        if (!suspendCourier(courier))
        {
            throw new IllegalStateException("Não foi possível reservar a IA do estafeta " + courier.getId());
        }
        try
        {
            final DeliveryManifest claimed = transact(OP_CREATE_CLAIM, null, null, preparing,
                    CargoLedger.Custody.CLAIMED_AT_DESTINATION, List.of(), () -> {});
            final DeliveryManifest traveling = transact(OP_DISPATCH_PICKUP, claimed,
                    CargoLedger.Custody.CLAIMED_AT_DESTINATION,
                    DeliveryStateMachine.transition(claimed, DeliveryState.PICKUP_TRAVEL, now).toBuilder()
                            .courier(courier.getId(), entityId(courier)).build(),
                    CargoLedger.Custody.CLAIMED_AT_DESTINATION, List.of(), () -> NavigationBridge.stop(courier));
            clearTracking(id);
            dispatchLeg(traveling, courier, originPos, destPos, now);
            LOGGER.info("ColonyLogistics: manifesto {} criado (PICKUP {} -> {}, {} itens, colono {})",
                    id, originColonyId, destColonyId, traveling.getTotalItems(), courier.getId());
            return traveling;
        }
        catch (final RuntimeException e)
        {
            restoreCourier(courier);
            clearTracking(id);
            throw e;
        }
    }

    // -------------------------------------------------------------------------
    // Cancelamento
    // -------------------------------------------------------------------------

    public DeliveryManifest cancel(final UUID id)
    {
        final DeliveryManifest current = data.getManifest(id);
        if (current == null)
        {
            throw new IllegalArgumentException("Manifesto não encontrado: " + id);
        }
        if (current.isTerminal() || !current.getState().isBeforeFinalDelivery())
        {
            throw new IllegalStateException("Cancelamento não permitido no estado " + current.getState());
        }
        final CargoLedger.LedgerRecord rec = ledger.get(id);
        if (rec == null)
        {
            throw new IllegalStateException("Manifesto sem registro de ledger: " + id);
        }
        final long now = level.getGameTime();
        final DeliveryManifest cancelled = DeliveryStateMachine.cancel(current, now);
        if (rec.custody() == CargoLedger.Custody.WITH_COURIER)
        {
            final IColony origin = ColonyAccess.find(level, current.getOriginColonyId());
            final WarehouseInventory originInv = origin == null ? null : new WarehouseInventory(level, origin);
            if (originInv == null || !originInv.isLoaded())
            {
                throw new IllegalStateException("Warehouse de origem descarregada; cancele quando o chunk estiver carregado");
            }
            final DeliveryManifest result = transact(OP_CANCEL_WITH_STASH, current,
                    CargoLedger.Custody.WITH_COURIER, cancelled,
                    CargoLedger.Custody.RELEASED, List.of(), () ->
                    {
                        restoreCourierById(current);
                        releaseEscrowTo(originInv, current.getCargo());
                    });
            clearTracking(id);
            return result;
        }
        final DeliveryManifest result = transact(OP_CANCEL_RELEASE, current, rec.custody(), cancelled,
                CargoLedger.Custody.RELEASED, List.of(), () -> restoreCourierById(current));
        clearTracking(id);
        return result;
    }

    // -------------------------------------------------------------------------
    // Morte do colono (política STASH_IN_ORIGIN_WAREHOUSE)
    // -------------------------------------------------------------------------

    public void onCourierDeath(final int originColonyId, final int citizenId, final RoutePoint deathPos)
    {
        // Estafetas são sempre escolhidos na colônia de origem do manifesto (findCitizen também usa
        // m.getOriginColonyId()). Sem casar colônia+citizenId, a morte de um cidadão qualquer da colônia
        // que por acaso tenha o mesmo citizenId de um estafeta alheio seria tratada como morte do estafeta.
        final DeliveryManifest manifest = findByCourier(originColonyId, citizenId);
        if (manifest == null || manifest.isTerminal())
        {
            return;
        }
        CourierAiSuspension.forget(originColonyId, citizenId);
        clearTracking(manifest.getId());
        final long now = level.getGameTime();
        final CargoLedger.LedgerRecord rec = ledger.get(manifest.getId());
        if (rec == null)
        {
            LOGGER.error("Colono {} morreu sem registro de ledger para {}", citizenId, manifest.getId());
            return;
        }
        LOGGER.warn("ColonyLogistics: colono {} morreu durante {} ({})", citizenId, manifest.getState(), manifest.getId());

        if (manifest.getState() == DeliveryState.RETURNING)
        {
            // Carga já entregue no destino final (PICKUP: origin é o destino final).
            if (manifest.getKind() == DeliveryKind.PICKUP && rec.custody() == CargoLedger.Custody.WITH_COURIER)
            {
                recoverPickupToOriginAfterDeath(manifest, deathPos, now);
                return;
            }
            final DeliveryManifest cleared = DeliveryStateMachine.onCourierDeath(manifest, deathPos, now)
                    .toBuilder().state(DeliveryState.RETURNING).build();
            transact(OP_CLEAR_COURIER, manifest, rec.custody(), cleared, rec.custody(), List.of(), () -> {});
            return;
        }

        if (rec.custody() != CargoLedger.Custody.WITH_COURIER)
        {
            // PICKUP ainda sem carga física: apenas reescala o colono.
            final DeliveryManifest recoverable = DeliveryStateMachine.onCourierDeath(manifest, deathPos, now);
            transact(OP_CLEAR_COURIER, manifest, rec.custody(),
                    recoverable.toBuilder().courier(null, null).build(), rec.custody(), List.of(), () -> {});
            return;
        }

        // A carga está no escrow durável do manifesto: EntityCitizen.die() derruba apenas
        // InventoryCitizen e não pode, portanto, perder nem duplicar esta carga.
        final DeliveryManifest recoverable = DeliveryStateMachine.onCourierDeath(manifest, deathPos, now);
        final IColony origin = ColonyAccess.find(level, manifest.getOriginColonyId());
        final WarehouseInventory originInv = origin == null ? null : new WarehouseInventory(level, origin);
        if (originInv == null || !originInv.isLoaded())
        {
            data.recordPendingMutation(new DeliverySavedData.PendingPhysicalMutation(manifest.getId(),
                    OP_STASH_ORIGIN, dimensionKey(level), PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                    originPosFor(manifest), manifest.getCargo(), now));
            transact(OP_CLEAR_COURIER, manifest, CargoLedger.Custody.WITH_COURIER,
                    recoverable, CargoLedger.Custody.WITH_COURIER, List.of(), () -> {});
            return;
        }
        stashCourierCargo(manifest, recoverable, originInv, OP_STASH_ORIGIN, now);
    }

    private void recoverPickupToOriginAfterDeath(final DeliveryManifest manifest, final RoutePoint deathPos, final long now)
    {
        final IColony origin = ColonyAccess.find(level, manifest.getOriginColonyId());
        final WarehouseInventory originInv = origin == null ? null : new WarehouseInventory(level, origin);
        if (originInv == null || !originInv.isLoaded())
        {
            data.recordPendingMutation(new DeliverySavedData.PendingPhysicalMutation(manifest.getId(),
                    OP_RETURN_PICKUP_TO_ORIGIN, dimensionKey(level), PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                    originPosFor(manifest), manifest.getCargo(), now));
            return;
        }
        final DeliveryManifest done = DeliveryStateMachine.transition(
                DeliveryStateMachine.onCourierDeath(manifest, deathPos, now), DeliveryState.DONE, now)
                .toBuilder().courier(null, null).deathPos(deathPos).build();
        transact(OP_RETURN_PICKUP_TO_ORIGIN, manifest, CargoLedger.Custody.WITH_COURIER, done,
                CargoLedger.Custody.DELIVERED_TO_TARGET, List.of(), () -> releaseEscrowTo(originInv, manifest.getCargo()));
        data.completePendingMutation(manifest.getId(), OP_RETURN_PICKUP_TO_ORIGIN);
        recordDeliveredHistory(manifest, now);
        clearTracking(manifest.getId());
    }

    private void stashCourierCargo(final DeliveryManifest current, final DeliveryManifest recoverable,
                                   final WarehouseInventory originInv, final String op, final long now)
    {
        transact(op, current, CargoLedger.Custody.WITH_COURIER, recoverable,
                CargoLedger.Custody.RETURNED_TO_SOURCE, List.of(), () ->
                {
                    releaseEscrowTo(originInv, current.getCargo());
                    restoreCourierById(current);
                });
        data.completePendingMutation(current.getId(), OP_STASH_ORIGIN);
        clearTracking(current.getId());
    }

    // -------------------------------------------------------------------------
    // Tick principal
    // -------------------------------------------------------------------------

    public void tick()
    {
        final long now = level.getGameTime();
        UUID waBlockedManifestId = null;
        if (data.hasPendingWriteAhead())
        {
            final DeliverySavedData.WriteAheadSpec wa = data.getPendingWriteAhead();
            waBlockedManifestId = wa.manifestId();
            if (now < lastWaRetryTick || now - lastWaRetryTick >= WA_RETRY_INTERVAL_TICKS)
            {
                lastWaRetryTick = now;
                try
                {
                    final boolean resolved = data.reconcilePendingWriteAhead(observeAll(), this::recoverInFlight);
                    ledger.restore(data.getLedgerRecords());
                    if (resolved)
                    {
                        clearTracking(waBlockedManifestId);
                        LOGGER.info("ColonyLogistics: write-ahead pendente resolvido durante o tick ({}); fluxo normal retomado",
                                wa.op());
                        waBlockedManifestId = null;
                    }
                }
                catch (final RuntimeException e)
                {
                    LOGGER.warn("ColonyLogistics: falha ao retentar reconciliação do write-ahead {} ({}): {}",
                            waBlockedManifestId, wa.op(), e.toString());
                }
            }
            if (data.hasPendingWriteAhead())
            {
                logWaitingThrottled(waBlockedManifestId, now,
                        "ColonyLogistics: write-ahead {} ({}) aguardando evidência física; manifesto {} em espera (demais seguem normais)",
                        data.getPendingWriteAheadOp(), waBlockedManifestId, waBlockedManifestId);
            }
            else
            {
                waBlockedManifestId = null;
            }
        }
        for (final DeliveryManifest m : new ArrayList<>(data.getManifests()))
        {
            if (m.isTerminal() || (waBlockedManifestId != null && waBlockedManifestId.equals(m.getId())))
            {
                continue;
            }
            try
            {
                tickManifest(m);
            }
            catch (final RuntimeException e)
            {
                if (data.hasPendingWriteAhead())
                {
                    // Outro manifesto não pode iniciar transação enquanto há WA único por dimensão pendente:
                    // aguarda sem spam de ERROR nem stack trace a cada tick.
                    logWaitingThrottled(m.getId(), now,
                            "ColonyLogistics: manifesto {} aguardando liberação do write-ahead por dimensão: {}",
                            m.getId(), e.toString());
                }
                else
                {
                    LOGGER.error("ColonyLogistics: erro ao processar manifesto {} (estado {})", m.getId(), m.getState(), e);
                }
            }
        }
    }

    private void tickManifest(final DeliveryManifest m)
    {
        final long now = level.getGameTime();
        final CargoLedger.LedgerRecord rec = ledger.get(m.getId());
        if (rec == null)
        {
            recoverMissingLedger(m, now);
            return;
        }
        final IColony origin = ColonyAccess.find(level, m.getOriginColonyId());
        final IColony dest = ColonyAccess.find(level, m.getDestColonyId());
        if (origin == null || dest == null)
        {
            LOGGER.warn("Colônia removida para manifesto {}; recuperando carga para origem", m.getId());
            if (origin != null && rec.custody() == CargoLedger.Custody.WITH_COURIER)
            {
                final WarehouseInventory originInv = new WarehouseInventory(level, origin);
                if (originInv.isLoaded())
                {
                    final DeliveryManifest cancelled = m.getState().isBeforeFinalDelivery()
                            ? DeliveryStateMachine.cancel(m, now)
                            : m.toBuilder().state(DeliveryState.FAILED).lastError("colony_removed")
                                    .timestamps(m.getCreatedAt(), now, now).build();
                    transact(OP_CANCEL_WITH_STASH, m, CargoLedger.Custody.WITH_COURIER, cancelled,
                            CargoLedger.Custody.RELEASED, List.of(), () ->
                            {
                                restoreCourierById(m);
                                releaseEscrowTo(originInv, m.getCargo());
                            });
                    clearTracking(m.getId());
                    return;
                }
                // Origem descarregada: mantém WITH_COURIER (escrow durável) e agenda a devolução.
                return;
            }
            final DeliveryManifest failed = DeliveryStateMachine.transition(m, DeliveryState.FAILED, now, "colony_removed");
            transact(OP_CANCEL_RELEASE, m, rec.custody(), failed, rec.custody(), List.of(), () -> restoreCourierById(m));
            clearTracking(m.getId());
            return;
        }

        // Pendência de chunk descarregado: conclui assim que o inventário correspondente carregar.
        if (completePendingIfLoaded(m, rec, now))
        {
            return;
        }

        switch (m.getState())
        {
            case PREPARING -> handlePreparing(m, rec, origin, dest, now);
            case RECOVERABLE -> handleRecoverable(m, rec, origin, dest, now);
            case OUTBOUND, PICKUP_TRAVEL -> handleOutbound(m, rec, origin, dest, now);
            case DELIVERING -> handleOutbound(m, rec, origin, dest, now);
            case RETURNING -> handleReturning(m, rec, origin, dest, now);
            case DONE, CANCELLED, FAILED -> { /* terminal */ }
        }
    }

    /**
     * Recuperação determinística de manifesto sem registro de ledger (ex.: registro movido
     * para quarentena no load). Nunca suspende o tick nem repete ERROR a cada tick:
     * - com escrow durável: devolve exatamente a carga do escrow à Warehouse de origem
     *   (quando carregada) via CANCEL_WITH_STASH e encerra o manifesto;
     * - sem escrow: nunca insere itens (evita duplicação); apenas libera o manifesto via
     *   CANCEL_RELEASE e restaura a IA do estafeta.
     */
    private void recoverMissingLedger(final DeliveryManifest m, final long now)
    {
        final DeliveryManifest terminal = (m.getState().isBeforeFinalDelivery()
                ? DeliveryStateMachine.cancel(m, now)
                : DeliveryStateMachine.transition(m, DeliveryState.FAILED, now, "ledger_recovered"))
                .toBuilder().courier(null, null).build();
        if (data.hasEscrow(m.getId()))
        {
            final IColony origin = ColonyAccess.find(level, m.getOriginColonyId());
            final WarehouseInventory originInv = origin == null ? null : new WarehouseInventory(level, origin);
            if (originInv == null || !originInv.isLoaded())
            {
                restoreCourierById(m);
                logWaitingThrottled(m.getId(), now,
                        "ColonyLogistics: manifesto {} sem ledger com carga no escrow; aguardando Warehouse de origem carregar",
                        m.getId());
                return;
            }
            final List<CargoEntry> escrowCargo = List.copyOf(data.getEscrow(m.getId()));
            transact(OP_CANCEL_WITH_STASH, m, CargoLedger.Custody.WITH_COURIER, terminal,
                    CargoLedger.Custody.RELEASED, List.of(), () ->
                    {
                        restoreCourierById(m);
                        releaseEscrowTo(originInv, escrowCargo);
                    });
            clearTracking(m.getId());
            LOGGER.warn("ColonyLogistics: manifesto {} sem ledger recuperado com devolução do escrow à origem", m.getId());
            return;
        }
        transact(OP_CANCEL_RELEASE, m, CargoLedger.Custody.RELEASED, terminal,
                CargoLedger.Custody.RELEASED, List.of(), () -> restoreCourierById(m));
        clearTracking(m.getId());
        LOGGER.warn("ColonyLogistics: manifesto {} sem ledger e sem escrow encerrado por liberação lógica (sem inserção física)", m.getId());
    }

    private boolean completePendingIfLoaded(final DeliveryManifest m, final CargoLedger.LedgerRecord rec, final long now)
    {
        for (final DeliverySavedData.PendingPhysicalMutation p : data.getPendingMutations())
        {
            if (!p.manifestId().equals(m.getId()))
            {
                continue;
            }
            switch (p.op())
            {
                case OP_STASH_ORIGIN -> {
                    final IColony origin = ColonyAccess.find(level, m.getOriginColonyId());
                    final WarehouseInventory originInv = origin == null ? null : new WarehouseInventory(level, origin);
                    if (originInv == null || !originInv.isLoaded())
                    {
                        return true;
                    }
                    stashCourierCargo(m, m, originInv, OP_STASH_ORIGIN, now);
                    return true;
                }
                case OP_DELIVER_TO_DEST -> {
                    final IColony dest = ColonyAccess.find(level, m.getDestColonyId());
                    final WarehouseInventory destInv = dest == null ? null : new WarehouseInventory(level, dest);
                    final ICitizenData courier = findCitizen(m.getOriginColonyId(), m.getCourierCitizenId());
                    if (destInv == null || !destInv.isLoaded())
                    {
                        return true;
                    }
                    deliverToDestination(m, courier, destInv, now);
                    return true;
                }
                case OP_PICKUP_FROM_DEST -> {
                    final IColony dest = ColonyAccess.find(level, m.getDestColonyId());
                    final WarehouseInventory destInv = dest == null ? null : new WarehouseInventory(level, dest);
                    final ICitizenData courier = findCitizen(m.getOriginColonyId(), m.getCourierCitizenId());
                    if (destInv == null || !destInv.isLoaded())
                    {
                        return true;
                    }
                    pickupFromDestination(m, courier, destInv, now);
                    return true;
                }
                case OP_RETURN_PICKUP_TO_ORIGIN -> {
                    final IColony origin = ColonyAccess.find(level, m.getOriginColonyId());
                    final WarehouseInventory originInv = origin == null ? null : new WarehouseInventory(level, origin);
                    if (originInv == null || !originInv.isLoaded())
                    {
                        return true;
                    }
                    final DeliveryManifest done = DeliveryStateMachine.transition(m, DeliveryState.DONE, now)
                            .toBuilder().courier(null, null).build();
                    transact(OP_RETURN_PICKUP_TO_ORIGIN, m, CargoLedger.Custody.WITH_COURIER, done,
                            CargoLedger.Custody.DELIVERED_TO_TARGET, List.of(),
                            () ->
                            {
                                releaseEscrowTo(originInv, m.getCargo());
                                restoreCourierById(m);
                            });
                    data.completePendingMutation(m.getId(), OP_RETURN_PICKUP_TO_ORIGIN);
                    recordDeliveredHistory(m, now);
                    clearTracking(m.getId());
                    return true;
                }
                default -> LOGGER.warn("Pendência desconhecida {} para {}", p.op(), m.getId());
            }
        }
        return false;
    }

    private void handlePreparing(final DeliveryManifest m, final CargoLedger.LedgerRecord rec,
                                 final IColony origin, final IColony dest, final long now)
    {
        final ICitizenData courier;
        try
        {
            courier = CourierSelection.requireDeliveryman(origin, occupiedCourierIds(m.getOriginColonyId(), m.getId()));
        }
        catch (final IllegalStateException e)
        {
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} aguardando estafeta (Deliveryman) livre na colônia {} ({})",
                    m.getId(), m.getOriginColonyId(), e.getMessage());
            return;
        }
        if (!suspendCourier(courier))
        {
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} aguardando IA disponível do estafeta {} (entidade/workBuilding indisponível)",
                    m.getId(), courier.getId());
            return;
        }
        try
        {
            final DeliveryState targetState = m.getKind() == DeliveryKind.SEND
                    ? DeliveryState.OUTBOUND : DeliveryState.PICKUP_TRAVEL;
            final DeliveryManifest transitioned = DeliveryStateMachine.transition(m, targetState, now);
            final DeliveryManifest assigned;
            if (rec.custody() == CargoLedger.Custody.HELD_AT_ORIGIN
                    || rec.custody() == CargoLedger.Custody.RETURNED_TO_SOURCE)
            {
                assigned = transitToCourier(transitioned, origin, courier, targetState, rec.custody());
            }
            else
            {
                assigned = transact(OP_DISPATCH_PICKUP, m, rec.custody(),
                        transitioned.toBuilder().courier(courier.getId(), entityId(courier)).build(),
                        rec.custody(), List.of(), () -> {});
            }
            clearTracking(m.getId());
            dispatchLeg(assigned, courier, originPosFor(assigned), destPosFor(assigned), now);
        }
        catch (final RuntimeException e)
        {
            restoreCourier(courier);
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: falha ao iniciar manifesto {} com estafeta {} (IA restaurada): {}",
                    m.getId(), courier.getId(), e.toString());
        }
    }

    private void handleRecoverable(final DeliveryManifest m, final CargoLedger.LedgerRecord rec,
                                   final IColony origin, final IColony dest, final long now)
    {
        if (rec.custody() == CargoLedger.Custody.WITH_COURIER)
        {
            // Aguardando mudança pendente de STASH_ORIGIN (tratada em completePendingIfLoaded).
            return;
        }
        if (rec.custody() == CargoLedger.Custody.DELIVERED_TO_TARGET)
        {
            // Carga já entregue fisicamente: cura manifestos presos em RECOVERABLE para RETURNING,
            // sem reprocessar carga (evita duplicação e destrava o retorno do estafeta).
            LOGGER.warn("ColonyLogistics: curando manifesto {} preso em RECOVERABLE com carga já entregue", m.getId());
            final DeliveryManifest healed = m.toBuilder()
                    .state(DeliveryState.RETURNING)
                    .courier(null, null)
                    .deathPos(null)
                    .lastError("")
                    .timestamps(m.getCreatedAt(), now, now)
                    .build();
            transact(OP_CLEAR_COURIER, m, rec.custody(), healed, rec.custody(), List.of(), () -> restoreCourierById(m));
            clearTracking(m.getId());
            return;
        }
        if (rec.custody() == CargoLedger.Custody.RELEASED)
        {
            final DeliveryManifest cancelled = DeliveryStateMachine.transition(m, DeliveryState.CANCELLED, now, "released");
            transact(OP_CLEAR_COURIER, m, rec.custody(), cancelled, rec.custody(), List.of(), () -> restoreCourierById(m));
            clearTracking(m.getId());
            return;
        }
        final DeliveryManifest preparing = DeliveryStateMachine.transition(m, DeliveryState.PREPARING, now)
                .toBuilder().courier(null, null).build();
        transact(OP_RECOVER_REASSIGN, m, rec.custody(), preparing, rec.custody(), List.of(), () -> restoreCourierById(m));
        clearTracking(m.getId());
    }

    private void handleOutbound(final DeliveryManifest m, final CargoLedger.LedgerRecord rec,
                                final IColony origin, final IColony dest, final long now)
    {
        final RoutePoint originPos = originPosFor(m);
        final RoutePoint destPos = destPosFor(m);
        if (originPos == null || destPos == null)
        {
            LOGGER.warn("Warehouse ausente para manifesto {}; aguardando reconstrução", m.getId());
            return;
        }
        final List<RoutePoint> route = RoutePlan.build(originPos, m.getWaypoints(), destPos);
        final int leg = Math.min(m.getActiveLegIndex(), RoutePlan.outboundLegCount(route) - 1);
        final RoutePoint target = route.get(leg + 1);
        final ICitizenData courier = activeCourier(m, origin);
        if (courier == null)
        {
            markRecoverableWithoutCourier(m, rec, now);
            return;
        }
        if (!arrived(m, courier, target, leg, FOOT, now))
        {
            redispatchIfNeeded(m, courier, target, now);
            return;
        }
        final boolean atDestination = target.equals(destPos) || leg >= RoutePlan.outboundLegCount(route) - 1;
        if (!atDestination)
        {
            advanceLeg(m, leg, courier, originPos, destPos, now);
            return;
        }
        final WarehouseInventory destInv = new WarehouseInventory(level, dest);
        if (!destInv.isLoaded())
        {
            // Carga permanece no escrow durável; mutação da Warehouse de destino fica pendente.
            data.recordPendingMutation(new DeliverySavedData.PendingPhysicalMutation(m.getId(),
                    m.getKind() == DeliveryKind.SEND ? OP_DELIVER_TO_DEST : OP_PICKUP_FROM_DEST,
                    dimensionKey(level), PhysicalCargo.CargoLocation.DEST_WAREHOUSE,
                    destPos, m.getCargo(), now));
            return;
        }
        if (m.getKind() == DeliveryKind.SEND)
        {
            deliverToDestination(m, courier, destInv, now);
        }
        else
        {
            pickupFromDestination(m, courier, destInv, now);
        }
    }

    private void handleReturning(final DeliveryManifest m, final CargoLedger.LedgerRecord rec,
                                 final IColony origin, final IColony dest, final long now)
    {
        final RoutePoint originPos = originPosFor(m);
        final RoutePoint destPos = destPosFor(m);
        if (originPos == null || destPos == null)
        {
            return;
        }
        final ICitizenData courier = activeCourier(m, origin);
        if (courier == null)
        {
            reassignReturningCourier(m, rec, origin, originPos, now);
            return;
        }
        if (!arrived(m, courier, originPos, RoutePlan.legCount(RoutePlan.build(originPos, m.getWaypoints(), destPos)) - 1,
                FOOT, now))
        {
            redispatchIfNeeded(m, courier, originPos, now);
            return;
        }
        if (m.getKind() == DeliveryKind.PICKUP && rec.custody() == CargoLedger.Custody.WITH_COURIER)
        {
            final WarehouseInventory originInv = new WarehouseInventory(level, origin);
            if (!originInv.isLoaded())
            {
                data.recordPendingMutation(new DeliverySavedData.PendingPhysicalMutation(m.getId(),
                        OP_RETURN_PICKUP_TO_ORIGIN, dimensionKey(level), PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                        originPos, m.getCargo(), now));
                return;
            }
            completePickupReturn(m, courier, originInv, now);
            return;
        }
        final DeliveryManifest done = DeliveryStateMachine.transition(m, DeliveryState.DONE, now)
                .toBuilder().courier(null, null).build();
        transact(OP_COMPLETE_DONE, m, rec.custody(), done, rec.custody(), List.of(),
                () -> restoreCourier(courier));
        clearTracking(m.getId());
        LOGGER.info("ColonyLogistics: manifesto {} concluído", m.getId());
    }

    private void reassignReturningCourier(final DeliveryManifest m, final CargoLedger.LedgerRecord rec,
                                          final IColony origin, final RoutePoint originPos, final long now)
    {
        final ICitizenData replacement;
        try
        {
            replacement = CourierSelection.requireDeliveryman(origin, occupiedCourierIds(m.getOriginColonyId(), m.getId()));
        }
        catch (final IllegalStateException e)
        {
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} aguardando estafeta livre para concluir retorno ({})",
                    m.getId(), e.getMessage());
            return;
        }
        if (!suspendCourier(replacement))
        {
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} aguardando IA disponível do estafeta {} para retorno",
                    m.getId(), replacement.getId());
            return;
        }
        try
        {
            final DeliveryManifest assigned = m.toBuilder()
                    .courier(replacement.getId(), entityId(replacement))
                    .deathPos(null)
                    .lastError("")
                    .timestamps(m.getCreatedAt(), now, m.getLastProgressTick())
                    .build();
            transact(OP_CLEAR_COURIER, m, rec.custody(), assigned, rec.custody(), List.of(),
                    () -> restoreCourierById(m));
            clearTracking(m.getId());
            dispatchTo(assigned, replacement, originPos, now);
            LOGGER.info("ColonyLogistics: estafeta {} reesignado ao retorno do manifesto {}",
                    replacement.getId(), m.getId());
        }
        catch (final RuntimeException e)
        {
            restoreCourier(replacement);
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: falha ao reescalar retorno do manifesto {} com estafeta {}: {}",
                    m.getId(), replacement.getId(), e.toString());
        }
    }

    private void deliverToDestination(final DeliveryManifest m, final ICitizenData courier,
                                      final WarehouseInventory destInv, final long now)
    {
        final DeliveryManifest delivering = DeliveryStateMachine.transition(m, DeliveryState.DELIVERING, now);
        final DeliveryManifest returning = DeliveryStateMachine.transition(delivering, DeliveryState.RETURNING, now)
                .toBuilder().activeLegIndex(RoutePlan.outboundLegCount(
                        RoutePlan.build(originPosFor(m), m.getWaypoints(), destPosFor(m)))).build();
        transact(OP_DELIVER_TO_DEST, m, CargoLedger.Custody.WITH_COURIER, returning,
                CargoLedger.Custody.DELIVERED_TO_TARGET, List.of(), () -> releaseEscrowTo(destInv, m.getCargo()));
        data.completePendingMutation(m.getId(), OP_DELIVER_TO_DEST);
        recordDeliveredHistory(m, now);
        clearTracking(m.getId());
        if (courier != null)
        {
            final RoutePoint originPos = originPosFor(returning);
            if (originPos != null)
            {
                dispatchTo(returning, courier, originPos, now);
            }
        }
        LOGGER.info("ColonyLogistics: carga do manifesto {} entregue na colônia {}", m.getId(), m.getDestColonyId());
    }

    private void pickupFromDestination(final DeliveryManifest m, final ICitizenData courier,
                                       final WarehouseInventory destInv, final long now)
    {
        final DeliveryManifest delivering = DeliveryStateMachine.transition(m, DeliveryState.DELIVERING, now);
        final DeliveryManifest returning = DeliveryStateMachine.transition(delivering, DeliveryState.RETURNING, now);
        transact(OP_PICKUP_FROM_DEST, m, CargoLedger.Custody.CLAIMED_AT_DESTINATION, returning,
                CargoLedger.Custody.WITH_COURIER, List.of(), () -> destInv.extract(m.getCargo()));
        data.completePendingMutation(m.getId(), OP_PICKUP_FROM_DEST);
        clearTracking(m.getId());
        if (courier != null)
        {
            final RoutePoint originPos = originPosFor(returning);
            if (originPos != null)
            {
                dispatchTo(returning, courier, originPos, now);
            }
        }
        LOGGER.info("ColonyLogistics: carga do manifesto {} coletada na colônia {}", m.getId(), m.getDestColonyId());
    }

    private void completePickupReturn(final DeliveryManifest m, final ICitizenData courier,
                                      final WarehouseInventory originInv, final long now)
    {
        final DeliveryManifest done = DeliveryStateMachine.transition(m, DeliveryState.DONE, now)
                .toBuilder().courier(null, null).build();
        transact(OP_RETURN_PICKUP_TO_ORIGIN, m, CargoLedger.Custody.WITH_COURIER, done,
                CargoLedger.Custody.DELIVERED_TO_TARGET, List.of(), () -> releaseEscrowTo(originInv, m.getCargo()));
        data.completePendingMutation(m.getId(), OP_RETURN_PICKUP_TO_ORIGIN);
        recordDeliveredHistory(m, now);
        if (courier != null)
        {
            restoreCourier(courier);
        }
        clearTracking(m.getId());
        LOGGER.info("ColonyLogistics: manifesto {} concluído (carga entregue na origem)", m.getId());
    }

    // -------------------------------------------------------------------------
    // Navegação trecho a trecho + avanço simulado
    // -------------------------------------------------------------------------

    private DeliveryManifest transitToCourier(final DeliveryManifest reserved, final IColony origin,
                                              final ICitizenData courier, final DeliveryState targetState,
                                              final CargoLedger.Custody beforeCustody)
    {
        final long now = level.getGameTime();
        final WarehouseInventory originInv = new WarehouseInventory(level, origin);
        if (!originInv.isLoaded())
        {
            throw new IllegalStateException("Warehouse de origem descarregada; não é possível escalar transporte");
        }
        final DeliveryManifest after = DeliveryStateMachine.transition(reserved, targetState, now)
                .toBuilder().courier(courier.getId(), entityId(courier)).build();
        return transact(OP_DISPATCH_TO_COURIER, reserved, beforeCustody, after,
                CargoLedger.Custody.WITH_COURIER, List.of(), () -> originInv.extract(reserved.getCargo()));
    }

    private void dispatchLeg(final DeliveryManifest m, final ICitizenData courier,
                             final RoutePoint originPos, final RoutePoint destPos, final long now)
    {
        if (originPos == null || destPos == null || courier == null)
        {
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} sem posição de origem/destino ou estafeta para despachar trecho",
                    m.getId());
            return;
        }
        final List<RoutePoint> route = RoutePlan.build(originPos, m.getWaypoints(), destPos);
        final RoutePoint target = RoutePlan.targetForLeg(route, Math.min(m.getActiveLegIndex(), route.size() - 2));
        dispatchTo(m, courier, target, now);
    }

    private void dispatchTo(final DeliveryManifest m, final ICitizenData courier, final RoutePoint target, final long now)
    {
        lastDispatchTick.put(m.getId(), now);
        stuckRetries.putIfAbsent(m.getId(), 0);
        if (courier != null && target != null && courier.getEntity().isPresent())
        {
            final Vec3 pos = courier.getEntity().orElseThrow().position();
            lastKnownPos.putIfAbsent(m.getId(), pos);
            lastMoveTick.putIfAbsent(m.getId(), now);
            // NavigationBridge fatia em <=700 blocos, exige chunk FULL carregado e faz dedup de path ativo.
            NavigationBridge.dispatchTo(level, courier, target,
                    ColonyLogisticsConfig.onPathCost.get(), ColonyLogisticsConfig.pathSearchRange.get());
        }
    }

    private void redispatchIfNeeded(final DeliveryManifest m, final ICitizenData courier,
                                    final RoutePoint target, final long now)
    {
        final long lastDispatch = lastDispatchTick.getOrDefault(m.getId(), now);
        if (now - lastDispatch < REDISPATCH_TICKS)
        {
            return;
        }
        if (courier.getEntity().isEmpty())
        {
            // Sem entidade carregada: nunca contar stuck nem recuperar; avanço lógico fica a cargo de arrived().
            lastDispatchTick.put(m.getId(), now);
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} aguardando entidade do estafeta {} (carga segura); avanço lógico conforme política",
                    m.getId(), courier.getId());
            return;
        }
        if (!NavigationBridge.isEntityTicking(courier))
        {
            // Chunk não entity-ticking: o vanilla não move a entidade. Nunca contar stuck nem recuperar.
            lastDispatchTick.put(m.getId(), now);
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} em chunk não entity-ticking (estafeta {}); aguardando jogador próximo / avanço simulado",
                    m.getId(), courier.getId());
            return;
        }
        if (!NavigationBridge.isTargetChunkLoaded(level, target))
        {
            // Alvo do waypoint ainda em chunk não carregado: avança até onde há chunk carregado
            // (NavigationBridge escolhe ponto carregado no segmento) sem contar stuck.
            lastKnownPos.put(m.getId(), courier.getEntity().orElseThrow().position());
            lastMoveTick.put(m.getId(), now);
            stuckRetries.put(m.getId(), 0);
            lastDispatchTick.put(m.getId(), now);
            NavigationBridge.dispatchTo(level, courier, target,
                    ColonyLogisticsConfig.onPathCost.get(), ColonyLogisticsConfig.pathSearchRange.get());
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} com chunk do alvo {} ainda descarregado; avançando em segmentos carregados",
                    m.getId(), target);
            return;
        }

        // Caso normal: entidade ticking e alvo em chunk carregado. Detecta falta de deslocamento real.
        final Vec3 pos = courier.getEntity().orElseThrow().position();
        final Vec3 anchor = lastKnownPos.get(m.getId());
        if (anchor == null || pos.distanceToSqr(anchor) >= MOVE_ANCHOR_DIST_SQR)
        {
            lastKnownPos.put(m.getId(), pos);
            lastMoveTick.put(m.getId(), now);
            stuckRetries.put(m.getId(), 0);
        }
        else if (now - lastMoveTick.getOrDefault(m.getId(), now) > STUCK_TICKS)
        {
            final int retries = stuckRetries.getOrDefault(m.getId(), 0) + 1;
            stuckRetries.put(m.getId(), retries);
            lastKnownPos.put(m.getId(), pos);
            lastMoveTick.put(m.getId(), now);
            LOGGER.warn("ColonyLogistics: manifesto {} sem deslocamento físico (tentativa {}), estado={}, colono={}, pathResult={}, cargoEmEscrow={}, pos={}, alvo={}",
                    m.getId(), retries, m.getState(), courier.getId(),
                    NavigationBridge.describePathResult(courier),
                    data.getEscrow(m.getId()).size(), pos, target);
            if (retries >= 3)
            {
                LOGGER.warn("ColonyLogistics: manifesto {} travado com chunks carregados; recuperando carga e restaurando IA", m.getId());
                markRecoverableWithoutCourier(m, ledger.get(m.getId()), now);
                return;
            }
            // Força recálculo imediato: stop() zera o PathResult, permitindo novo setPathJob já abaixo.
            NavigationBridge.stop(courier);
        }
        dispatchTo(m, courier, target, now);
    }

    private boolean arrived(final DeliveryManifest m, final ICitizenData courier, final RoutePoint target,
                            final int leg, final TransportMode mode, final long now)
    {
        if (NavigationBridge.reached(courier, target, mode.arrivalRadius()))
        {
            simulatedProgress.remove(m.getId());
            simulatedFrom.remove(m.getId());
            return true;
        }
        if (courier.getEntity().isPresent() && NavigationBridge.isEntityTicking(courier))
        {
            // Movimento físico real possível e em andamento: nunca simular por cima do caminhamento real.
            simulatedProgress.remove(m.getId());
            simulatedFrom.remove(m.getId());
            return false;
        }
        if (!ChunkPolicy.simulateUnloaded())
        {
            return false;
        }
        // Entidade ausente OU em chunk não entity-ticking (congelada pelo vanilla): SIMULATED_ADVANCE.
        final RoutePoint from = simulatedFrom.computeIfAbsent(m.getId(), k -> simulationStartPoint(m, courier, target));
        final double distance = from.distanceTo(target);
        final double progress = simulatedProgress.merge(m.getId(), mode.simulatedBlocksPerTick(), Double::sum);
        if (progress >= Math.max(0.0D, distance - mode.arrivalRadius()))
        {
            simulatedProgress.remove(m.getId());
            simulatedFrom.put(m.getId(), target);
            return true;
        }
        return false;
    }

    private RoutePoint simulationStartPoint(final DeliveryManifest m, final ICitizenData courier, final RoutePoint target)
    {
        if (courier.getEntity().isPresent())
        {
            final Vec3 pos = courier.getEntity().orElseThrow().position();
            return new RoutePoint((int) Math.floor(pos.x), (int) Math.floor(pos.y), (int) Math.floor(pos.z));
        }
        final Vec3 known = lastKnownPos.get(m.getId());
        if (known != null)
        {
            return new RoutePoint((int) Math.floor(known.x), (int) Math.floor(known.y), (int) Math.floor(known.z));
        }
        if (m.getDeathPos() != null)
        {
            return m.getDeathPos();
        }
        final RoutePoint originPos = originPosFor(m);
        return originPos != null ? originPos : target;
    }

    private void advanceLeg(final DeliveryManifest m, final int leg, final ICitizenData courier,
                            final RoutePoint originPos, final RoutePoint destPos, final long now)
    {
        final List<RoutePoint> route = RoutePlan.build(originPos, m.getWaypoints(), destPos);
        final int nextLeg = RoutePlan.advanceLeg(route, leg);
        final DeliveryManifest advanced = m.toBuilder()
                .activeLegIndex(nextLeg)
                .timestamps(m.getCreatedAt(), now, now)
                .build();
        final CargoLedger.LedgerRecord rec = ledger.get(m.getId());
        transact(OP_CLEAR_COURIER, m, rec.custody(), advanced, rec.custody(), List.of(), () -> {});
        final RoutePoint nextTarget = RoutePlan.targetForLeg(route, nextLeg);
        simulatedFrom.put(m.getId(), route.get(leg + 1));
        simulatedProgress.remove(m.getId());
        stuckRetries.put(m.getId(), 0);
        lastMoveTick.put(m.getId(), now);
        if (courier != null && courier.getEntity().isPresent())
        {
            lastKnownPos.put(m.getId(), courier.getEntity().orElseThrow().position());
        }
        dispatchTo(advanced, courier, nextTarget, now);
    }

    private void markRecoverableWithoutCourier(final DeliveryManifest m, final CargoLedger.LedgerRecord rec, final long now)
    {
        if (rec == null)
        {
            return;
        }
        // Nunca deixar o estafeta vivo com IA noop para sempre: restaura antes de desvincular.
        restoreCourierById(m);
        final CargoLedger.Custody custody = rec.custody();
        if (custody == CargoLedger.Custody.DELIVERED_TO_TARGET || custody == CargoLedger.Custody.RELEASED)
        {
            // Carga já saiu do escrow (entregue ou liberada): nunca reprocessar nem marcar RECOVERABLE.
            final DeliveryState resolved = custody == CargoLedger.Custody.RELEASED
                    ? DeliveryState.CANCELLED : DeliveryState.RETURNING;
            final DeliveryManifest healed = m.toBuilder()
                    .state(resolved)
                    .courier(null, null)
                    .deathPos(null)
                    .lastError("")
                    .timestamps(m.getCreatedAt(), now, m.getLastProgressTick())
                    .build();
            transact(OP_CLEAR_COURIER, m, custody, healed, custody, List.of(), () -> {});
            clearTracking(m.getId());
            return;
        }
        if (custody != CargoLedger.Custody.WITH_COURIER)
        {
            final DeliveryManifest recoverable = m.toBuilder()
                    .state(DeliveryState.RECOVERABLE)
                    .courier(null, null)
                    .deathPos(null)
                    .lastError("courier_unavailable")
                    .timestamps(m.getCreatedAt(), now, m.getLastProgressTick())
                    .build();
            transact(OP_CLEAR_COURIER, m, custody, recoverable, custody, List.of(), () -> {});
            clearTracking(m.getId());
            return;
        }

        // custody == WITH_COURIER (carga no escrow durável do manifesto).
        final IColony origin = ColonyAccess.find(level, m.getOriginColonyId());
        final WarehouseInventory originInv = origin == null ? null : new WarehouseInventory(level, origin);
        if (m.getKind() == DeliveryKind.PICKUP && m.getState() == DeliveryState.RETURNING)
        {
            // PICKUP em retorno já carrega o destino final (= origem): concluir sem reprocessar.
            if (originInv != null && originInv.isLoaded())
            {
                final DeliveryManifest done = DeliveryStateMachine.transition(m, DeliveryState.DONE, now)
                        .toBuilder()
                        .courier(null, null)
                        .deathPos(null)
                        .lastError("")
                        .timestamps(m.getCreatedAt(), now, m.getLastProgressTick())
                        .build();
                transact(OP_RETURN_PICKUP_TO_ORIGIN, m, CargoLedger.Custody.WITH_COURIER, done,
                        CargoLedger.Custody.DELIVERED_TO_TARGET, List.of(),
                        () -> releaseEscrowTo(originInv, m.getCargo()));
                data.completePendingMutation(m.getId(), OP_RETURN_PICKUP_TO_ORIGIN);
                recordDeliveredHistory(m, now);
            }
            else
            {
                data.recordPendingMutation(new DeliverySavedData.PendingPhysicalMutation(m.getId(),
                        OP_RETURN_PICKUP_TO_ORIGIN, dimensionKey(level), PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                        originPosFor(m), m.getCargo(), now));
                final DeliveryManifest cleared = m.toBuilder()
                        .courier(null, null)
                        .deathPos(null)
                        .lastError("courier_unavailable")
                        .timestamps(m.getCreatedAt(), now, m.getLastProgressTick())
                        .build();
                transact(OP_CLEAR_COURIER, m, CargoLedger.Custody.WITH_COURIER, cleared,
                        CargoLedger.Custody.WITH_COURIER, List.of(), () -> {});
            }
            clearTracking(m.getId());
            return;
        }

        // SEND (ou demais) com carga em escrow: devolve ao estoque da origem (ou pendência) e marca RECOVERABLE.
        final DeliveryManifest recoverable = m.toBuilder()
                .state(DeliveryState.RECOVERABLE)
                .courier(null, null)
                .deathPos(null)
                .lastError("courier_unavailable")
                .timestamps(m.getCreatedAt(), now, m.getLastProgressTick())
                .build();
        if (originInv != null && originInv.isLoaded())
        {
            stashCourierCargo(m, recoverable, originInv, OP_STASH_ORIGIN, now);
        }
        else
        {
            data.recordPendingMutation(new DeliverySavedData.PendingPhysicalMutation(m.getId(),
                    OP_STASH_ORIGIN, dimensionKey(level), PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                    originPosFor(m), m.getCargo(), now));
            transact(OP_CLEAR_COURIER, m, CargoLedger.Custody.WITH_COURIER, recoverable,
                    CargoLedger.Custody.WITH_COURIER, List.of(), () -> {});
            clearTracking(m.getId());
        }
    }

    // -------------------------------------------------------------------------
    // Write-ahead / reconciliação / utilitários
    // -------------------------------------------------------------------------

    private interface PhysicalAction
    {
        void run();
    }

    private DeliveryManifest transact(final String op, final DeliveryManifest before, final CargoLedger.Custody beforeCustody,
                                      final DeliveryManifest after, final CargoLedger.Custody afterCustody,
                                      final List<CargoEntry> inFlight, final PhysicalAction action)
    {
        final CargoLedger.LedgerRecord beforeRec = before == null ? null : record(before, beforeCustody);
        final CargoLedger.LedgerRecord afterRec = record(after, afterCustody);
        final DeliveryManifest ref = before == null ? after : before;
        final List<CargoEntry> beforeEscrow = data.getEscrow(after.getId());
        final List<CargoEntry> afterEscrow = afterCustody == CargoLedger.Custody.WITH_COURIER
                ? CargoEntry.merge(after.getCargo()) : List.of();
        final DeliverySavedData.WriteAheadSpec spec = new DeliverySavedData.WriteAheadSpec(op, before, beforeRec,
                after, afterRec, originPosFor(ref), destPosFor(ref), inFlight, beforeEscrow, afterEscrow);
        data.recordWriteAhead(spec);
        try
        {
            action.run();
            data.commit(after, afterRec);
            ledger.restore(data.getLedgerRecords());
            return after;
        }
        catch (final RuntimeException e)
        {
            // Nunca reinsere carga aqui: a mutação física já reverte a si própria e o
            // rollback restaura o escrow do WA. Reinserção dupla criaria itens (A3).
            data.rollback();
            ledger.restore(data.getLedgerRecords());
            throw new IllegalStateException("Transação " + op + " falhou; write-ahead revertido", e);
        }
    }

    private static CargoLedger.LedgerRecord record(final DeliveryManifest m, final CargoLedger.Custody custody)
    {
        return new CargoLedger.LedgerRecord(m.getId(), m.getKind(), m.getCargo(), custody, m.getUpdatedAt());
    }

    /**
     * Insere fisicamente a carga do escrow na Warehouse. O escrow é limpo apenas no
     * commit da transação (após a inserção confirmada), nunca antes dela.
     */
    private void releaseEscrowTo(final WarehouseInventory inv, final List<CargoEntry> cargo)
    {
        if (cargo.isEmpty())
        {
            return;
        }
        if (!inv.insert(ManifestSerializer.toItemStacks(cargo)))
        {
            throw new IllegalStateException("Falha ao inserir carga do escrow na Warehouse");
        }
    }

    private Map<UUID, List<PhysicalCargo>> observeAll()
    {
        final Map<UUID, List<PhysicalCargo>> result = new HashMap<>();
        for (final DeliveryManifest m : data.getManifests())
        {
            result.put(m.getId(), observeFor(m, data.getLedgerRecord(m.getId())));
        }
        final DeliverySavedData.WriteAheadSpec wa = data.getPendingWriteAhead();
        if (wa != null && wa.manifestId() != null && !result.containsKey(wa.manifestId()))
        {
            result.put(wa.manifestId(), observeFor(wa.after(), wa.afterLedger()));
        }
        return result;
    }

    private List<PhysicalCargo> observeFor(final DeliveryManifest m, final CargoLedger.LedgerRecord rec)
    {
        if (m == null)
        {
            return List.of();
        }
        final String dim = dimensionKey(level);
        final RoutePoint originPos = originPosFor(m);
        final RoutePoint destPos = destPosFor(m);
        // Observa sempre os três contêineres possíveis: a reconciliação do write-ahead
        // precisa distinguir "antes" e "depois" mesmo quando a custódia atual é outra.
        final List<PhysicalCargo> result = new ArrayList<>();
        result.add(observeWarehouse(dim, PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE,
                originPos, m.getOriginColonyId(), m.getCargo()));
        result.add(observeWarehouse(dim, PhysicalCargo.CargoLocation.DEST_WAREHOUSE,
                destPos, m.getDestColonyId(), m.getCargo()));
        // WITH_COURIER ⇒ carga no escrow durável do manifesto (nunca em InventoryCitizen).
        // O escrow sempre é conhecido, mesmo com chunks descarregados ou colono morto.
        result.add(PhysicalCargo.of(dim, PhysicalCargo.CargoLocation.COURIER, null,
                filterCargo(data.getEscrow(m.getId()), m.getCargo())));
        return result;
    }

    private PhysicalCargo observeWarehouse(final String dim, final PhysicalCargo.CargoLocation location,
                                           final RoutePoint pos, final int colonyId, final List<CargoEntry> cargo)
    {
        if (pos == null)
        {
            return PhysicalCargo.unknown(dim, location);
        }
        final IColony colony = ColonyAccess.find(level, colonyId);
        final WarehouseInventory inv = colony == null ? null : new WarehouseInventory(level, colony);
        if (inv == null || !inv.isLoaded())
        {
            return PhysicalCargo.unknown(dim, location);
        }
        return PhysicalCargo.of(dim, location, pos, filterCargo(inv.snapshot(), cargo));
    }

    private static List<CargoEntry> filterCargo(final List<CargoEntry> actual, final List<CargoEntry> expected)
    {
        final Map<String, Integer> available = new HashMap<>();
        for (final CargoEntry e : actual)
        {
            available.merge(e.itemId() + "|" + e.nbtBase64(), e.count(), Integer::sum);
        }
        final List<CargoEntry> result = new ArrayList<>();
        for (final CargoEntry e : expected)
        {
            final String key = e.itemId() + "|" + e.nbtBase64();
            final int take = Math.min(e.count(), available.getOrDefault(key, 0));
            if (take > 0)
            {
                result.add(new CargoEntry(e.itemId(), take, e.nbtBase64()));
                available.put(key, available.get(key) - take);
            }
        }
        return CargoEntry.merge(result);
    }

    /**
     * Credita a carga in-flight no escrow durável do manifesto, sem tocar em chunks ou
     * inventários (A3): o escrow é o destino/varredouro de toda carga sem contêiner físico.
     */
    private List<PhysicalCargo> recoverInFlight(final DeliverySavedData.WriteAheadSpec spec)
    {
        final List<CargoEntry> combined = new ArrayList<>(spec.afterEscrow());
        combined.addAll(spec.inFlight());
        final List<CargoEntry> recovered = CargoEntry.merge(combined);
        if (!recovered.isEmpty())
        {
            data.putEscrow(spec.manifestId(), recovered);
        }
        return observeFor(spec.before(), spec.beforeLedger());
    }

    private RoutePoint originPosFor(final DeliveryManifest m)
    {
        final IColony origin = ColonyAccess.find(level, m.getOriginColonyId());
        final RoutePoint pos = toPoint(ColonyAccess.warehousePos(origin));
        return pos != null && origin != null && origin.getDimension().location().equals(level.dimension().location())
                ? pos : null;
    }

    private RoutePoint destPosFor(final DeliveryManifest m)
    {
        final IColony dest = ColonyAccess.find(level, m.getDestColonyId());
        final RoutePoint pos = toPoint(ColonyAccess.warehousePos(dest));
        return pos != null && dest != null && dest.getDimension().location().equals(level.dimension().location())
                ? pos : null;
    }

    private static RoutePoint toPoint(final net.minecraft.core.BlockPos pos)
    {
        return pos == null ? null : new RoutePoint(pos.getX(), pos.getY(), pos.getZ());
    }

    private static Integer entityId(final ICitizenData citizen)
    {
        return citizen.getEntity().map(e -> e.getId()).orElse(null);
    }

    private IColony requireColony(final int id)
    {
        final IColony colony = ColonyAccess.find(level, id);
        if (colony == null || !colony.getDimension().location().equals(level.dimension().location()))
        {
            throw new IllegalArgumentException("Colônia " + id + " não encontrada nesta dimensão");
        }
        return colony;
    }

    private static RoutePoint requireOriginPos(final IColony origin)
    {
        final RoutePoint pos = toPoint(ColonyAccess.warehousePos(origin));
        if (pos == null)
        {
            throw new IllegalStateException("Colônia de origem não possui Warehouse");
        }
        return pos;
    }

    private static RoutePoint requireDestPos(final IColony dest)
    {
        final RoutePoint pos = toPoint(ColonyAccess.warehousePos(dest));
        if (pos == null)
        {
            throw new IllegalStateException("Colônia de destino não possui Warehouse");
        }
        return pos;
    }

    private boolean suspendCourier(final ICitizenData courier)
    {
        if (courier == null || !CourierAiSuspension.suspend(courier))
        {
            return false;
        }
        final Integer entityId = entityId(courier);
        if (entityId != null)
        {
            ColonyLogisticsNetwork.sendToAll(new CourierHighlightMessage(entityId));
        }
        return true;
    }

    private void restoreCourier(final ICitizenData courier)
    {
        if (courier == null)
        {
            return;
        }
        NavigationBridge.stop(courier);
        CourierAiSuspension.restore(courier);
    }

    private void restoreCourierById(final DeliveryManifest m)
    {
        final ICitizenData courier = findCitizen(m.getOriginColonyId(), m.getCourierCitizenId());
        if (courier != null)
        {
            restoreCourier(courier);
        }
        if (m.getCourierCitizenId() != null)
        {
            CourierAiSuspension.forget(m.getOriginColonyId(), m.getCourierCitizenId());
        }
    }

    private ICitizenData activeCourier(final DeliveryManifest m, final IColony origin)
    {
        if (m.getCourierCitizenId() == null)
        {
            return null;
        }
        final ICitizenData citizen = findCitizen(m.getOriginColonyId(), m.getCourierCitizenId());
        if (citizen == null || origin == null || !CourierSelection.isDeliveryman(citizen)
                || citizen.getEntity().map(e -> e.isDeadOrDying()).orElse(false))
        {
            return null;
        }
        // Detecta recriação do corpo da entidade (mesmo ICitizenData, novo Entity): re-despacha o path.
        final UUID currentUuid = citizen.getEntity().map(e -> e.getUUID()).orElse(null);
        final UUID prevUuid = lastCourierEntityUuid.get(m.getId());
        final long now = level.getGameTime();
        if (currentUuid != null)
        {
            if (prevUuid != null && !prevUuid.equals(currentUuid))
            {
                LOGGER.warn("ColonyLogistics: entidade do estafeta {} foi recriada ({}) no manifesto {}; re-despachando path",
                        citizen.getId(), currentUuid, m.getId());
                lastDispatchTick.remove(m.getId());
                lastKnownPos.remove(m.getId());
                lastMoveTick.remove(m.getId());
            }
            lastCourierEntityUuid.put(m.getId(), currentUuid);
        }
        else if (prevUuid != null)
        {
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: entidade do estafeta {} ausente no manifesto {} (carga segura no escrow)",
                    citizen.getId(), m.getId());
            lastCourierEntityUuid.remove(m.getId());
            lastDispatchTick.remove(m.getId());
        }
        // Após restart ou recriação da IA, garanta que a IA nativa não sobrescreva a rota.
        // Se a suspensão falhar agora (ex.: entidade sem chunk ticking), mantém o manifesto
        // com o mesmo estafeta e tenta novamente nos próximos ticks (log espaçado).
        if (!CourierAiSuspension.isSuspended(citizen) && !suspendCourier(citizen))
        {
            logWaitingThrottled(m.getId(), now,
                    "ColonyLogistics: manifesto {} aguardando suspensão de IA do estafeta {} (carga segura)",
                    m.getId(), citizen.getId());
        }
        return citizen;
    }

    private ICitizenData findCitizen(final int colonyId, final Integer citizenId)
    {
        if (citizenId == null)
        {
            return null;
        }
        final IColony colony = ColonyAccess.find(level, colonyId);
        if (colony == null)
        {
            return null;
        }
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            if (c.getId() == citizenId)
            {
                return c;
            }
        }
        return null;
    }

    private DeliveryManifest findByCourier(final int originColonyId, final int citizenId)
    {
        for (final DeliveryManifest m : data.getManifests())
        {
            if (!m.isTerminal() && m.getOriginColonyId() == originColonyId
                    && m.getCourierCitizenId() != null && m.getCourierCitizenId() == citizenId)
            {
                return m;
            }
        }
        return null;
    }



    private static void requireCargo(final List<CargoEntry> cargo)
    {
        if (cargo == null || cargo.isEmpty())
        {
            throw new IllegalArgumentException("Nenhuma carga informada");
        }
        if (!FOOT.canCarry(cargo))
        {
            throw new IllegalArgumentException("Carga excede a capacidade do transporte a pé (" + FOOT.capacity() + ")");
        }
    }

}
