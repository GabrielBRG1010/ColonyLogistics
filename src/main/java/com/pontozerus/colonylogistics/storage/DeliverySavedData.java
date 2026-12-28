package com.pontozerus.colonylogistics.storage;

import com.mojang.logging.LogUtils;
import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.domain.CargoLedger;
import com.pontozerus.colonylogistics.domain.DeliveryHistoryEntry;
import com.pontozerus.colonylogistics.domain.DeliveryKind;
import com.pontozerus.colonylogistics.domain.DeliveryManifest;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import com.pontozerus.colonylogistics.domain.WriteAheadPolicy;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SavedData único do mod. Regras de segurança (revisão A3):
 * <ol>
 *   <li>Write-ahead gravado atomicamente em arquivo dedicado ANTES de qualquer movimentação
 *       física de inventário e antes de atualizar o estado em memória.</li>
 *   <li>O write-ahead registra estado anterior E esperado, além da dimensão/posição física,
 *       permitindo decidir no boot entre {@code commit} e {@code rollback} sem duplicar itens.</li>
 *   <li>Mutações de TE adiadas ({@code SIMULATED_ADVANCE}) são persistidas como pendências
 *       até confirmação da mutação física quando o chunk carregar.</li>
 *   <li>Entradas corrompidas, duplicadas ou de outra dimensão são postas em quarentena.</li>
 * </ol>
 */
public final class DeliverySavedData extends SavedData
{
    public static final String NAME = "colonylogistics_deliveries";
    private static final int VERSION = 1;
    private static final String WA_FILENAME = "colonylogistics_writeahead.dat";
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String TAG_VERSION = "version";
    private static final String TAG_MANIFESTS = "manifests";
    private static final String TAG_LEDGER = "ledger";
    private static final String TAG_QUARANTINE = "quarantine";
    private static final String TAG_WRITE_AHEAD = "writeAhead";
    private static final String TAG_PENDING = "pendingMutations";
    private static final String TAG_OP = "op";
    private static final String TAG_TICK = "tick";
    private static final String TAG_MANIFEST_ID = "manifestId";
    private static final String TAG_BEFORE_MANIFEST = "beforeManifest";
    private static final String TAG_BEFORE_LEDGER = "beforeLedger";
    private static final String TAG_AFTER_MANIFEST = "afterManifest";
    private static final String TAG_AFTER_LEDGER = "afterLedger";
    private static final String TAG_ORIGIN_POS = "originPos";
    private static final String TAG_DEST_POS = "destPos";
    private static final String TAG_DIMENSION = "dimension";
    private static final String TAG_LOCATION = "location";
    private static final String TAG_POS = "pos";
    private static final String TAG_KNOWN = "known";
    private static final String TAG_CUSTODY = "custody";
    private static final String TAG_CREATED = "createdAt";
    private static final String TAG_IN_FLIGHT = "inFlight";
    private static final String TAG_CARGO = "cargo";
    private static final String TAG_ESCROW = "escrow";
    private static final String TAG_BEFORE_ESCROW = "beforeEscrow";
    private static final String TAG_AFTER_ESCROW = "afterEscrow";
    private static final String TAG_HISTORY = "history";
    private static final int MAX_HISTORY_ENTRIES = 250;

    /** Especificação completa de uma mutação transacional (antes, depois e localizações físicas). */
    public record WriteAheadSpec(String op, DeliveryManifest before, CargoLedger.LedgerRecord beforeLedger,
                                 DeliveryManifest after, CargoLedger.LedgerRecord afterLedger,
                                 RoutePoint originPos, RoutePoint destPos, List<CargoEntry> inFlight,
                                 List<CargoEntry> beforeEscrow, List<CargoEntry> afterEscrow)
    {
        public WriteAheadSpec
        {
            inFlight = CargoEntry.merge(inFlight);
            beforeEscrow = CargoEntry.merge(beforeEscrow);
            afterEscrow = CargoEntry.merge(afterEscrow);
        }

        public WriteAheadSpec(final String op, final DeliveryManifest before, final CargoLedger.LedgerRecord beforeLedger,
                              final DeliveryManifest after, final CargoLedger.LedgerRecord afterLedger,
                              final RoutePoint originPos, final RoutePoint destPos)
        {
            this(op, before, beforeLedger, after, afterLedger, originPos, destPos, List.of(), List.of(), List.of());
        }

        public WriteAheadSpec(final String op, final DeliveryManifest before, final CargoLedger.LedgerRecord beforeLedger,
                              final DeliveryManifest after, final CargoLedger.LedgerRecord afterLedger,
                              final RoutePoint originPos, final RoutePoint destPos, final List<CargoEntry> inFlight)
        {
            this(op, before, beforeLedger, after, afterLedger, originPos, destPos, inFlight, List.of(), List.of());
        }

        public UUID manifestId()
        {
            return after.getId();
        }
    }

    /** Intenção de mutação de TE ainda não confirmada (chunk descarregado / SIMULATED_ADVANCE). */
    public record PendingPhysicalMutation(UUID manifestId, String op, String dimension,
                                          PhysicalCargo.CargoLocation location, RoutePoint pos,
                                          List<CargoEntry> cargo, long createdAt)
    {
        public PendingPhysicalMutation
        {
            cargo = CargoEntry.merge(cargo);
        }
    }

    private ServerLevel level;
    private String currentDimension = "";
    private final Map<UUID, DeliveryManifest> manifests = new LinkedHashMap<>();
    private final Map<UUID, CargoLedger.LedgerRecord> ledger = new LinkedHashMap<>();
    private final Map<UUID, List<CargoEntry>> escrow = new LinkedHashMap<>();
    private final List<CompoundTag> quarantine = new ArrayList<>();
    private final List<PendingPhysicalMutation> pendingMutations = new ArrayList<>();
    private final List<DeliveryHistoryEntry> history = new ArrayList<>();
    private WriteAheadSpec writeAhead;
    private List<String> bootIssues = List.of();

    public DeliverySavedData()
    {
    }

    public static DeliverySavedData load(final ServerLevel level, final CompoundTag tag)
    {
        final DeliverySavedData data = new DeliverySavedData();
        data.level = level;
        data.currentDimension = dimensionOf(level);
        data.deserialize(tag);
        data.loadDurableWriteAhead();
        return data;
    }

    public static DeliverySavedData create(final ServerLevel level)
    {
        final DeliverySavedData data = new DeliverySavedData();
        data.level = level;
        data.currentDimension = dimensionOf(level);
        return data;
    }

    private static String dimensionOf(final ServerLevel level)
    {
        return level == null ? "" : level.dimension().location().toString();
    }

    private void deserialize(final CompoundTag tag)
    {
        if (tag.contains(TAG_VERSION) && tag.getInt(TAG_VERSION) != VERSION)
        {
            LOGGER.error("Versão desconhecida de DeliverySavedData: {} (schema esperado {})",
                    tag.getInt(TAG_VERSION), VERSION);
            quarantine.add(tag.copy());
            return;
        }
        for (final Tag t : tag.getList(TAG_MANIFESTS, Tag.TAG_COMPOUND))
        {
            if (!(t instanceof CompoundTag ct))
            {
                quarantine.add(new CompoundTag());
                continue;
            }
            try
            {
                final DeliveryManifest m = ManifestSerializer.decode(ct);
                if (!currentDimension.isEmpty() && !m.getDimension().equals(currentDimension))
                {
                    LOGGER.warn("Manifesto de dimensão incompatível ({}) movido para quarentena: {}",
                            m.getDimension(), m.getId());
                    quarantine.add(ct.copy());
                    continue;
                }
                if (manifests.putIfAbsent(m.getId(), m) != null)
                {
                    LOGGER.error("Manifesto duplicado movido para quarentena: {}", m.getId());
                    quarantine.add(ct.copy());
                }
            }
            catch (final RuntimeException e)
            {
                LOGGER.error("Manifest corrompido movido para quarentena", e);
                quarantine.add(ct.copy());
            }
        }
        for (final Tag t : tag.getList(TAG_LEDGER, Tag.TAG_COMPOUND))
        {
            if (!(t instanceof CompoundTag rt))
            {
                continue;
            }
            try
            {
                final UUID id = rt.getUUID(TAG_MANIFEST_ID);
                final DeliveryManifest m = manifests.get(id);
                if (m == null)
                {
                    quarantine.add(rt.copy());
                    continue;
                }
                final CargoLedger.LedgerRecord record = decodeLedger(rt, m.getKind());
                if (ledger.putIfAbsent(id, record) != null)
                {
                    LOGGER.error("Registro de ledger duplicado movido para quarentena: {}", id);
                    quarantine.add(rt.copy());
                }
            }
            catch (final RuntimeException e)
            {
                LOGGER.error("Registro de ledger corrompido movido para quarentena", e);
                quarantine.add(rt.copy());
            }
        }
        for (final Tag t : tag.getList(TAG_ESCROW, Tag.TAG_COMPOUND))
        {
            if (!(t instanceof CompoundTag et))
            {
                continue;
            }
            try
            {
                final UUID id = et.getUUID(TAG_MANIFEST_ID);
                final List<CargoEntry> cargo = et.contains(TAG_CARGO, Tag.TAG_LIST)
                        ? decodeCargoList(et, TAG_CARGO) : List.of();
                if (!manifests.containsKey(id))
                {
                    LOGGER.warn("Escrow órfão movido para quarentena: {}", id);
                    quarantine.add(et.copy());
                    continue;
                }
                final List<CargoEntry> merged = CargoEntry.merge(cargo);
                if (!merged.isEmpty())
                {
                    escrow.put(id, merged);
                }
            }
            catch (final RuntimeException e)
            {
                LOGGER.error("Escrow corrompido movido para quarentena", e);
                quarantine.add(et.copy());
            }
        }
        for (final Tag t : tag.getList(TAG_QUARANTINE, Tag.TAG_COMPOUND))
        {
            if (t instanceof CompoundTag ct)
            {
                quarantine.add(ct.copy());
            }
        }
        for (final Tag t : tag.getList(TAG_PENDING, Tag.TAG_COMPOUND))
        {
            if (t instanceof CompoundTag pt)
            {
                try
                {
                    final PendingPhysicalMutation pending = decodePending(pt);
                    if (!manifests.containsKey(pending.manifestId())
                            || (pending.dimension() != null && !pending.dimension().equals(currentDimension)))
                    {
                        LOGGER.warn("Pendência física órfã/de outra dimensão movida para quarentena: {} ({})",
                                pending.manifestId(), pending.dimension());
                        quarantine.add(pt.copy());
                        continue;
                    }
                    pendingMutations.add(pending);
                }
                catch (final RuntimeException e)
                {
                    LOGGER.error("Pendência física corrompida", e);
                    quarantine.add(pt.copy());
                }
            }
        }
        for (final Tag t : tag.getList(TAG_HISTORY, Tag.TAG_COMPOUND))
        {
            if (t instanceof CompoundTag ht)
            {
                try
                {
                    history.add(HistorySerializer.decode(ht));
                }
                catch (final RuntimeException e)
                {
                    LOGGER.error("Entrada de histórico corrompida", e);
                    quarantine.add(ht.copy());
                }
            }
        }
        if (tag.contains(TAG_WRITE_AHEAD, Tag.TAG_COMPOUND))
        {
            try
            {
                final WriteAheadSpec loaded = decodeWriteAhead(tag.getCompound(TAG_WRITE_AHEAD));
                if (isWriteAheadForCurrentDimension(loaded))
                {
                    writeAhead = loaded;
                    LOGGER.warn("Write-ahead pendente carregado (op={}): {}",
                            writeAhead.op(), writeAhead.manifestId());
                }
                else
                {
                    LOGGER.error("Write-ahead no SavedData pertence a outra dimensão; movido para quarentena: {}",
                            loaded.manifestId());
                    quarantine.add(tag.getCompound(TAG_WRITE_AHEAD).copy());
                }
            }
            catch (final RuntimeException e)
            {
                LOGGER.error("Write-ahead corrompido no SavedData; tentando arquivo dedicado", e);
            }
        }
    }

    private boolean isWriteAheadForCurrentDimension(final WriteAheadSpec spec)
    {
        return spec != null && spec.after() != null
                && (currentDimension.isEmpty() || currentDimension.equals(spec.after().getDimension()))
                && (spec.before() == null || currentDimension.isEmpty()
                        || currentDimension.equals(spec.before().getDimension()));
    }

    @Override
    public CompoundTag save(final CompoundTag tag)
    {
        tag.putInt(TAG_VERSION, VERSION);
        final ListTag manifestList = new ListTag();
        for (final DeliveryManifest m : manifests.values())
        {
            manifestList.add(ManifestSerializer.encode(m));
        }
        tag.put(TAG_MANIFESTS, manifestList);

        final ListTag ledgerList = new ListTag();
        for (final CargoLedger.LedgerRecord r : ledger.values())
        {
            ledgerList.add(encodeLedger(r));
        }
        tag.put(TAG_LEDGER, ledgerList);

        final ListTag escrowList = new ListTag();
        for (final Map.Entry<UUID, List<CargoEntry>> e : escrow.entrySet())
        {
            final CompoundTag et = new CompoundTag();
            et.putUUID(TAG_MANIFEST_ID, e.getKey());
            et.put(TAG_CARGO, encodeCargoList(e.getValue()));
            escrowList.add(et);
        }
        tag.put(TAG_ESCROW, escrowList);

        final ListTag quarantineList = new ListTag();
        for (final CompoundTag q : quarantine)
        {
            quarantineList.add(q.copy());
        }
        tag.put(TAG_QUARANTINE, quarantineList);

        final ListTag pendingList = new ListTag();
        for (final PendingPhysicalMutation p : pendingMutations)
        {
            pendingList.add(encodePending(p));
        }
        tag.put(TAG_PENDING, pendingList);

        final ListTag historyList = new ListTag();
        for (final DeliveryHistoryEntry e : history)
        {
            historyList.add(HistorySerializer.encode(e));
        }
        tag.put(TAG_HISTORY, historyList);

        if (writeAhead != null)
        {
            tag.put(TAG_WRITE_AHEAD, encodeWriteAhead(writeAhead));
        }
        return tag;
    }

    /** Registra entradas de uma entrega confirmada de forma idempotente (mais recentes primeiro). */
    public void recordHistory(final List<DeliveryHistoryEntry> entries)
    {
        if (entries == null || entries.isEmpty())
        {
            return;
        }
        boolean changed = false;
        for (final DeliveryHistoryEntry e : entries)
        {
            if (!history.contains(e))
            {
                history.add(0, e);
                changed = true;
            }
        }
        if (changed)
        {
            while (history.size() > MAX_HISTORY_ENTRIES)
            {
                history.remove(history.size() - 1);
            }
            setDirty();
            flushMain();
        }
    }

    public List<DeliveryHistoryEntry> getHistory()
    {
        return Collections.unmodifiableList(history);
    }

    /**
     * Passo 1 da transação: persiste o write-ahead de forma durável ANTES de tocar em
     * qualquer inventário. Propaga IOException como UncheckedIOException (A3-03).
     */
    public void recordWriteAhead(final WriteAheadSpec spec)
    {
        if (writeAhead != null)
        {
            throw new IllegalStateException("Write-ahead já pendente: " + writeAhead.op());
        }
        if (level == null)
        {
            throw new IllegalStateException("ServerLevel indisponível: write-ahead durável impossível");
        }
        if (spec.before() != null && !spec.before().getDimension().equals(currentDimension))
        {
            throw new IllegalStateException("Dimensão do manifesto incompatível com o nível");
        }
        final CompoundTag wa = encodeWriteAhead(spec);
        atomicWriteDurable(wa);
        writeAhead = spec;
        setDirty();
        flushMain();
    }

    /** Passo 3 da transação: confirma o estado final (incluindo escrow) e remove o write-ahead durável. */
    public void commit(final DeliveryManifest after, final CargoLedger.LedgerRecord afterLedger)
    {
        requireWriteAheadFor(after.getId());
        validateCommit(after, afterLedger);
        final WriteAheadSpec spec = writeAhead;
        manifests.put(after.getId(), after);
        ledger.put(after.getId(), afterLedger);
        applyEscrow(after.getId(), spec.afterEscrow());
        // Limpa o WA da memória ANTES de persistir o SavedData principal: se o processo cair entre
        // flushMain() e a remoção do arquivo dedicado, o SavedData principal já contém o estado after
        // e NÃO contém a tag writeAhead antiga (e se o arquivo dedicado sobrar, o boot reconcilia de forma idempotente).
        writeAhead = null;
        setDirty();
        flushMain();
        deleteDurableWriteAhead();
    }

    /** Restaura o estado pré-mutação (incluindo escrow) e remove o write-ahead durável. */
    public void rollback()
    {
        if (writeAhead == null)
        {
            throw new IllegalStateException("Nenhum write-ahead para rollback");
        }
        final WriteAheadSpec spec = writeAhead;
        final UUID id = spec.manifestId();
        if (spec.before() != null)
        {
            manifests.put(id, spec.before());
        }
        else
        {
            manifests.remove(id);
        }
        if (spec.beforeLedger() != null)
        {
            ledger.put(id, spec.beforeLedger());
        }
        else
        {
            ledger.remove(id);
        }
        applyEscrow(id, spec.beforeEscrow());
        writeAhead = null;
        setDirty();
        flushMain();
        deleteDurableWriteAhead();
    }

    private void applyEscrow(final UUID manifestId, final List<CargoEntry> cargo)
    {
        final List<CargoEntry> merged = CargoEntry.merge(cargo);
        if (merged.isEmpty())
        {
            escrow.remove(manifestId);
        }
        else
        {
            escrow.put(manifestId, merged);
        }
    }

    /** Registra mutação de TE adiada ANTES do commit (A3-02). */
    public void recordPendingMutation(final PendingPhysicalMutation mutation)
    {
        for (final PendingPhysicalMutation existing : pendingMutations)
        {
            if (existing.manifestId().equals(mutation.manifestId()) && existing.op().equals(mutation.op()))
            {
                return; // idempotente
            }
        }
        pendingMutations.add(mutation);
        setDirty();
        flushMain();
    }

    /** Confirma a execução física da mutação adiada quando o chunk carrega. */
    public void completePendingMutation(final UUID manifestId, final String op)
    {
        if (pendingMutations.removeIf(p -> p.manifestId().equals(manifestId) && p.op().equals(op)))
        {
            setDirty();
            flushMain();
        }
    }

    /**
     * Reconciliação no boot usando localização física + dimensão. Decide entre commit e
     * rollback de write-ahead apenas quando a observação física corresponde exatamente
     * ao estado "antes" ou "depois"; caso contrário mantém o WA e reporta intervenção.
     */
    public List<String> reconcileOnBoot(final Map<UUID, List<PhysicalCargo>> physicalByManifest)
    {
        return reconcileOnBoot(physicalByManifest, null);
    }

    /**
     * @param inFlightRecovery callback opcional que recoloca no inventário de origem a carga
     *                         registrada em {@code inFlight} quando um crash ocorreu no
     *                         intervalo entre extração e inserção (A3 — sem perda/duplicação).
     */
    public List<String> reconcileOnBoot(final Map<UUID, List<PhysicalCargo>> physicalByManifest,
                                        final java.util.function.Function<WriteAheadSpec, List<PhysicalCargo>> inFlightRecovery)
    {
        final List<String> issues = new ArrayList<>();
        for (final DeliveryManifest m : manifests.values())
        {
            final CargoLedger.LedgerRecord r = ledger.get(m.getId());
            if (r == null)
            {
                continue; // CargoLedger.reconcileWithExpected reporta "sem registro de ledger" uma única vez
            }
            // WITH_COURIER: a carga física real está no escrow durável do manifesto (nunca em InventoryCitizen).
            // Conferência exata e independente de chunks carregados ou estoque compartilhado da Warehouse.
            if (r.custody() == CargoLedger.Custody.WITH_COURIER
                    && !CargoEntry.merge(escrow.getOrDefault(m.getId(), List.of()))
                            .equals(CargoEntry.merge(m.getCargo())))
            {
                issues.add("Escrow divergente da custódia WITH_COURIER para " + m.getId());
            }
        }
        // Checagens estruturais (manifesto sem ledger, ledger órfão, carga/custódia incompatíveis)
        // sem acusar divergência física falsa por chunk descarregado ou custódia já liberada/entregue.
        issues.addAll(new CargoLedger().reconcileWithExpected(manifests.values(), ledger.values(), Map.of(), Map.of()));

        resolveWriteAhead(physicalByManifest, inFlightRecovery, issues);

        if (!pendingMutations.isEmpty())
        {
            LOGGER.info("ColonyLogistics: {} mutação(ões) física(s) adiada(s) aguardando chunk carregado (serão concluídas no tick)",
                    pendingMutations.size());
        }
        bootIssues = List.copyOf(issues);
        if (!bootIssues.isEmpty())
        {
            LOGGER.error("Reconciliação de carga encontrou {} divergência(s): {}", bootIssues.size(), bootIssues);
        }
        return bootIssues;
    }

    /**
     * Retenta a reconciliação do write-ahead durante o tick (retentativa periódica). Não trava
     * o tick dos demais manifestos nem gera log em ERROR por tentativa. Retorna {@code true}
     * quando não há mais write-ahead pendente.
     */
    public boolean reconcilePendingWriteAhead(
            final Map<UUID, List<PhysicalCargo>> physicalByManifest,
            final java.util.function.Function<WriteAheadSpec, List<PhysicalCargo>> inFlightRecovery)
    {
        if (writeAhead == null)
        {
            return true;
        }
        final UUID waId = writeAhead.manifestId();
        final List<String> notes = new ArrayList<>();
        final boolean resolved = resolveWriteAhead(physicalByManifest, inFlightRecovery, notes);
        if (resolved)
        {
            bootIssues = bootIssues.stream()
                    .filter(s -> !(s.startsWith("Write-ahead pendente") && s.contains(waId.toString())))
                    .toList();
        }
        else if (!notes.isEmpty())
        {
            LOGGER.debug("ColonyLogistics: reconciliação ainda não concluiu write-ahead {}: {}", waId, notes);
        }
        return resolved;
    }

    private boolean resolveWriteAhead(
            final Map<UUID, List<PhysicalCargo>> physicalByManifest,
            final java.util.function.Function<WriteAheadSpec, List<PhysicalCargo>> inFlightRecovery,
            final List<String> issues)
    {
        if (writeAhead == null)
        {
            return true;
        }
        final WriteAheadSpec spec = writeAhead;
        final UUID id = spec.manifestId();
        final List<PhysicalCargo> rawSnapshots = physicalByManifest.get(id);
        final List<PhysicalCargo> snapshots = rawSnapshots == null ? List.of() : rawSnapshots;
        final boolean anyUnknown = snapshots.isEmpty()
                || snapshots.stream().anyMatch(s -> !s.known() || !s.dimension().equals(currentDimension));
        final List<PhysicalCargo> beforeExpected = expectedPhysical(spec.before(), spec.beforeLedger(),
                spec.originPos(), spec.destPos(), currentDimension);
        final List<PhysicalCargo> afterExpected = expectedPhysical(spec.after(), spec.afterLedger(),
                spec.originPos(), spec.destPos(), currentDimension);
        // O escrow é durável no SavedData, mas pode estar defasado do WA se o crash
        // ocorreu entre a mutação física e o commit. A decisão usa o escrow do WA.
        final List<CargoEntry> combinedEscrow = new ArrayList<>(spec.afterEscrow());
        combinedEscrow.addAll(spec.inFlight());
        final List<CargoEntry> escrowAfter = CargoEntry.merge(combinedEscrow);
        final List<PhysicalCargo> beforeSnapshots = withEscrow(snapshots, currentDimension, spec.beforeEscrow());
        final List<PhysicalCargo> afterSnapshots = withEscrow(snapshots, currentDimension, escrowAfter);
        final boolean matchesBefore = !anyUnknown && beforeExpected != null
                && matches(beforeSnapshots, beforeExpected);
        final boolean matchesAfter = !anyUnknown && afterExpected != null
                && matches(afterSnapshots, afterExpected);

        final DeliveryManifest persistedManifest = manifests.get(id);
        final CargoLedger.LedgerRecord persistedLedger = ledger.get(id);
        final List<CargoEntry> expectedPersistedEscrow = spec.inFlight().isEmpty() ? spec.afterEscrow() : escrowAfter;
        final boolean alreadyCommitted = persistedManifest != null && persistedManifest.equals(spec.after())
                && persistedLedger != null && persistedLedger.equals(spec.afterLedger())
                && CargoEntry.merge(getEscrow(id)).equals(CargoEntry.merge(expectedPersistedEscrow));

        final WriteAheadPolicy.Action decision = WriteAheadPolicy.decide(
                spec.op(), spec.before(), spec.beforeLedger(), spec.after(), spec.afterLedger(),
                spec.inFlight(), spec.beforeEscrow(), spec.afterEscrow(),
                alreadyCommitted, anyUnknown, matchesBefore, matchesAfter,
                inFlightRecovery != null && !spec.inFlight().isEmpty());

        switch (decision)
        {
            case COMMIT -> {
                LOGGER.warn("Write-ahead concluído por commit ({}): {} (alreadyCommitted={}, anyUnknown={})",
                        spec.op(), id, alreadyCommitted, anyUnknown);
                commitResolvedWriteAhead(spec, escrowAfter);
                return true;
            }
            case ROLLBACK -> {
                LOGGER.warn("Write-ahead revertido por rollback ({}): {}", spec.op(), id);
                rollback();
                return true;
            }
            case RECOVER_IN_FLIGHT -> {
                LOGGER.warn("Carga in-flight detectada para {} ({}); creditando no escrow durável", id, spec.op());
                try
                {
                    final List<PhysicalCargo> afterRecovery = inFlightRecovery.apply(spec);
                    final List<PhysicalCargo> safeRecovered = afterRecovery == null ? List.of() : afterRecovery;
                    final boolean recUnknown = safeRecovered.isEmpty() || safeRecovered.stream()
                            .anyMatch(s -> !s.known() || !s.dimension().equals(currentDimension));
                    final boolean recMatchesAfter = !recUnknown && afterExpected != null
                            && matches(withEscrow(safeRecovered, currentDimension, escrowAfter), afterExpected);
                    final boolean recMatchesBefore = !recUnknown && beforeExpected != null
                            && matches(withEscrow(safeRecovered, currentDimension, spec.beforeEscrow()), beforeExpected);
                    if (recMatchesAfter && !recMatchesBefore)
                    {
                        LOGGER.warn("Write-ahead concluído após recuperação in-flight: {} ({})", id, spec.op());
                        commitResolvedWriteAhead(spec, escrowAfter);
                        return true;
                    }
                    if (recMatchesBefore && !recMatchesAfter)
                    {
                        LOGGER.warn("Write-ahead revertido após recuperação in-flight: {} ({})", id, spec.op());
                        rollback();
                        return true;
                    }
                }
                catch (final RuntimeException e)
                {
                    LOGGER.error("Falha ao recuperar carga in-flight para {}", id, e);
                }
                issues.add("Recuperação in-flight ainda não confirmada para " + id + " (op=" + spec.op() + ")");
                return false;
            }
            case KEEP_PENDING -> {
                issues.add("Write-ahead pendente aguardando evidência física para " + id + " (op=" + spec.op() + ")");
                return false;
            }
        }
        return false;
    }

    private void commitResolvedWriteAhead(final WriteAheadSpec spec, final List<CargoEntry> escrowAfter)
    {
        commit(spec.after(), spec.afterLedger());
        if (!spec.inFlight().isEmpty())
        {
            putEscrow(spec.manifestId(), escrowAfter);
        }
    }

    public DeliveryManifest getManifest(final UUID id)
    {
        return manifests.get(id);
    }

    public CargoLedger.LedgerRecord getLedgerRecord(final UUID id)
    {
        return ledger.get(id);
    }

    public Collection<DeliveryManifest> getManifests()
    {
        return Collections.unmodifiableCollection(manifests.values());
    }

    public Collection<CargoLedger.LedgerRecord> getLedgerRecords()
    {
        return Collections.unmodifiableCollection(ledger.values());
    }

    public List<PendingPhysicalMutation> getPendingMutations()
    {
        return Collections.unmodifiableList(pendingMutations);
    }

    public List<CargoEntry> getEscrow(final UUID manifestId)
    {
        return escrow.getOrDefault(manifestId, List.of());
    }

    public boolean hasEscrow(final UUID manifestId)
    {
        return !getEscrow(manifestId).isEmpty();
    }

    public void putEscrow(final UUID manifestId, final List<CargoEntry> cargo)
    {
        final List<CargoEntry> merged = CargoEntry.merge(cargo);
        if (merged.isEmpty())
        {
            escrow.remove(manifestId);
        }
        else
        {
            escrow.put(manifestId, merged);
        }
        setDirty();
        flushMain();
    }

    public void clearEscrow(final UUID manifestId)
    {
        escrow.remove(manifestId);
        setDirty();
        flushMain();
    }

    public List<String> getBootIssues()
    {
        return bootIssues;
    }

    public boolean hasPendingWriteAhead()
    {
        return writeAhead != null;
    }

    public String getPendingWriteAheadOp()
    {
        return writeAhead == null ? "" : writeAhead.op();
    }

    public WriteAheadSpec getPendingWriteAhead()
    {
        return writeAhead;
    }

    public UUID getPendingWriteAheadManifestId()
    {
        return writeAhead == null ? null : writeAhead.manifestId();
    }

    /**
     * Localização física esperada para cada estado de custódia.
     * Posições podem ser {@code null} (contêiner não localizado/descarregado): nesse caso o
     * snapshot esperado também tem {@code pos == null}, que {@link PhysicalCargo#matches} trata
     * como curinga; a confiabilidade da observação é garantida pela flag {@code known} de quem observa.
     */
    public static List<PhysicalCargo> expectedPhysical(final DeliveryManifest manifest,
                                                       final CargoLedger.LedgerRecord record,
                                                       final RoutePoint originPos, final RoutePoint destPos,
                                                       final String dimension)
    {
        if (record == null || manifest == null)
        {
            return null;
        }
        final List<CargoEntry> cargo = manifest.getCargo();
        return switch (record.custody())
        {
            case HELD_AT_ORIGIN, RETURNED_TO_SOURCE ->
                    List.of(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE, originPos, cargo));
            case WITH_COURIER ->
                    List.of(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.COURIER, null, cargo));
            case DELIVERED_TO_TARGET ->
                    manifest.getKind() == DeliveryKind.SEND
                            ? List.of(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.DEST_WAREHOUSE, destPos, cargo))
                            : List.of(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE, originPos, cargo));
            case CLAIMED_AT_DESTINATION ->
                    List.of(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.DEST_WAREHOUSE, destPos, cargo));
            case RELEASED ->
                    // Carga devolvida/liberada na origem (CANCEL_WITH_STASH insere na Warehouse de origem).
                    List.of(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.ORIGIN_WAREHOUSE, originPos, cargo));
        };
    }

    private static boolean matches(final List<PhysicalCargo> observed, final List<PhysicalCargo> expected)
    {
        for (final PhysicalCargo e : expected)
        {
            boolean found = false;
            for (final PhysicalCargo o : observed)
            {
                if (o.matches(e.dimension(), e.location(), e.pos(), e.cargo()))
                {
                    found = true;
                    break;
                }
            }
            if (!found)
            {
                return false;
            }
        }
        // Não pode haver carga física extra conhecida fora do esperado.
        for (final PhysicalCargo o : observed)
        {
            boolean covered = false;
            for (final PhysicalCargo e : expected)
            {
                if (o.dimension().equals(e.dimension()) && o.location() == e.location()
                        && o.cargo().equals(e.cargo()))
                {
                    covered = true;
                    break;
                }
            }
            if (!covered && !o.cargo().isEmpty())
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Substitui a observação de custódia COURIER pelo escrow da transação em julgamento.
     * O escrow não depende de chunk carregado, mas pode estar defasado do write-ahead se
     * o processo caiu entre a mutação física e o commit/rollback.
     */
    private static List<PhysicalCargo> withEscrow(final List<PhysicalCargo> snapshots,
                                                  final String dimension,
                                                  final List<CargoEntry> escrowCargo)
    {
        final List<PhysicalCargo> result = new ArrayList<>();
        boolean found = false;
        for (final PhysicalCargo s : snapshots)
        {
            if (s.location() == PhysicalCargo.CargoLocation.COURIER)
            {
                result.add(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.COURIER, null, escrowCargo));
                found = true;
            }
            else
            {
                result.add(s);
            }
        }
        if (!found)
        {
            result.add(PhysicalCargo.of(dimension, PhysicalCargo.CargoLocation.COURIER, null, escrowCargo));
        }
        return result;
    }

    private void requireWriteAheadFor(final UUID id)
    {
        if (writeAhead == null || !id.equals(writeAhead.manifestId()))
        {
            throw new IllegalStateException("Commit sem write-ahead correspondente para " + id);
        }
    }

    private void validateCommit(final DeliveryManifest after, final CargoLedger.LedgerRecord afterLedger)
    {
        if (afterLedger == null)
        {
            throw new IllegalStateException("Commit exige registro de ledger");
        }
        if (!afterLedger.manifestId().equals(after.getId()))
        {
            throw new IllegalStateException("ID do ledger divergente do manifesto no commit");
        }
        if (!CargoEntry.merge(afterLedger.cargo()).equals(CargoEntry.merge(after.getCargo())))
        {
            throw new IllegalStateException("Carga do ledger divergente do manifesto no commit");
        }
        if (writeAhead.before() != null
                && !CargoEntry.merge(writeAhead.before().getCargo()).equals(CargoEntry.merge(after.getCargo())))
        {
            throw new IllegalStateException("Conservação de carga violada entre before e after");
        }
        if (writeAhead.beforeLedger() != null
                && !CargoEntry.merge(writeAhead.beforeLedger().cargo()).equals(CargoEntry.merge(afterLedger.cargo())))
        {
            throw new IllegalStateException("Conservação de carga violada no ledger");
        }
    }

    private Path durablePath()
    {
        // Exatamente a pasta data/ do DimensionDataStorage desta dimensão (ServerChunkCache usa
        // LevelStorageAccess.getDimensionPath(dimension)/data -> DimensionType.getStorageFolder):
        // Overworld -> <mundo>/data, Nether -> <mundo>/DIM-1/data, End -> <mundo>/DIM1/data.
        // Antes todas as dimensões usavam getWorldPath(ROOT)/data e sobrescreviam/apagavam o WA umas das outras.
        return DimensionType.getStorageFolder(level.dimension(), level.getServer().getWorldPath(LevelResource.ROOT))
                .normalize().resolve("data").resolve(WA_FILENAME);
    }

    private void atomicWriteDurable(final CompoundTag tag)
    {
        final Path target = durablePath();
        final Path tmp = target.resolveSibling(WA_FILENAME + ".tmp");
        try
        {
            Files.createDirectories(target.getParent());
            NbtIo.writeCompressed(tag, tmp.toFile());
            try
            {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            catch (final AtomicMoveNotSupportedException e)
            {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        catch (final IOException e)
        {
            throw new UncheckedIOException("Falha ao gravar write-ahead durável", e);
        }
    }

    private void deleteDurableWriteAhead()
    {
        try
        {
            Files.deleteIfExists(durablePath());
        }
        catch (final IOException e)
        {
            throw new UncheckedIOException("Falha ao remover write-ahead durável", e);
        }
    }

    private void loadDurableWriteAhead()
    {
        if (writeAhead != null || level == null)
        {
            return;
        }
        final Path path = durablePath();
        if (!Files.exists(path))
        {
            return;
        }
        try
        {
            final WriteAheadSpec loaded = decodeWriteAhead(NbtIo.readCompressed(path.toFile()));
            if (!isWriteAheadForCurrentDimension(loaded))
            {
                LOGGER.warn("Write-ahead em disco é de outra dimensão ({}); ignorado nesta dimensão ({}), arquivo preservado",
                        loaded.after() == null ? "?" : loaded.after().getDimension(), currentDimension);
                return;
            }
            writeAhead = loaded;
            LOGGER.warn("Write-ahead recuperado do arquivo dedicado (op={}): {}",
                    writeAhead.op(), writeAhead.manifestId());
        }
        catch (final IOException | RuntimeException e)
        {
            LOGGER.error("Falha ao ler write-ahead durável; mantido para inspeção manual", e);
        }
    }

    private void flushMain()
    {
        level.getDataStorage().save();
    }

    private static CompoundTag encodeWriteAhead(final WriteAheadSpec s)
    {
        final CompoundTag wa = new CompoundTag();
        wa.putString(TAG_OP, s.op());
        wa.putString(TAG_MANIFEST_ID, s.manifestId().toString());
        wa.putLong(TAG_TICK, 0L);
        if (s.before() != null)
        {
            wa.put(TAG_BEFORE_MANIFEST, ManifestSerializer.encode(s.before()));
        }
        if (s.beforeLedger() != null)
        {
            wa.put(TAG_BEFORE_LEDGER, encodeLedger(s.beforeLedger()));
        }
        if (s.after() != null)
        {
            wa.put(TAG_AFTER_MANIFEST, ManifestSerializer.encode(s.after()));
        }
        if (s.afterLedger() != null)
        {
            wa.put(TAG_AFTER_LEDGER, encodeLedger(s.afterLedger()));
        }
        if (s.originPos() != null)
        {
            wa.putIntArray(TAG_ORIGIN_POS, posArray(s.originPos()));
        }
        if (s.destPos() != null)
        {
            wa.putIntArray(TAG_DEST_POS, posArray(s.destPos()));
        }
        if (!s.inFlight().isEmpty())
        {
            wa.put(TAG_IN_FLIGHT, encodeCargoList(s.inFlight()));
        }
        if (!s.beforeEscrow().isEmpty())
        {
            wa.put(TAG_BEFORE_ESCROW, encodeCargoList(s.beforeEscrow()));
        }
        if (!s.afterEscrow().isEmpty())
        {
            wa.put(TAG_AFTER_ESCROW, encodeCargoList(s.afterEscrow()));
        }
        return wa;
    }

    private static ListTag encodeCargoList(final List<CargoEntry> cargo)
    {
        final ListTag list = new ListTag();
        for (final CargoEntry e : cargo)
        {
            final CompoundTag et = new CompoundTag();
            et.putString("item", e.itemId());
            et.putInt("count", e.count());
            if (!e.nbtBase64().isEmpty())
            {
                et.putString("nbt", e.nbtBase64());
            }
            list.add(et);
        }
        return list;
    }

    private static List<CargoEntry> decodeCargoList(final CompoundTag tag, final String key)
    {
        final List<CargoEntry> cargo = new ArrayList<>();
        for (final Tag ct : tag.getList(key, Tag.TAG_COMPOUND))
        {
            final CompoundTag e = (CompoundTag) ct;
            final CargoEntry entry = new CargoEntry(e.getString("item"), e.getInt("count"), e.getString("nbt"));
            ManifestSerializer.validateEntry(entry);
            cargo.add(entry);
        }
        return CargoEntry.merge(cargo);
    }

    private static WriteAheadSpec decodeWriteAhead(final CompoundTag wa)
    {
        final DeliveryManifest before = wa.contains(TAG_BEFORE_MANIFEST, Tag.TAG_COMPOUND)
                ? ManifestSerializer.decode(wa.getCompound(TAG_BEFORE_MANIFEST)) : null;
        final DeliveryManifest after = wa.contains(TAG_AFTER_MANIFEST, Tag.TAG_COMPOUND)
                ? ManifestSerializer.decode(wa.getCompound(TAG_AFTER_MANIFEST)) : null;
        if (after == null)
        {
            throw new IllegalArgumentException("Write-ahead sem estado after");
        }
        final DeliveryKind kind = after.getKind();
        final CargoLedger.LedgerRecord beforeLedger = wa.contains(TAG_BEFORE_LEDGER, Tag.TAG_COMPOUND)
                ? decodeLedger(wa.getCompound(TAG_BEFORE_LEDGER), kind) : null;
        final CargoLedger.LedgerRecord afterLedger = wa.contains(TAG_AFTER_LEDGER, Tag.TAG_COMPOUND)
                ? decodeLedger(wa.getCompound(TAG_AFTER_LEDGER), kind) : null;
        return new WriteAheadSpec(wa.getString(TAG_OP), before, beforeLedger, after, afterLedger,
                readPos(wa, TAG_ORIGIN_POS), readPos(wa, TAG_DEST_POS),
                wa.contains(TAG_IN_FLIGHT, Tag.TAG_LIST) ? decodeCargoList(wa, TAG_IN_FLIGHT) : List.of(),
                wa.contains(TAG_BEFORE_ESCROW, Tag.TAG_LIST) ? decodeCargoList(wa, TAG_BEFORE_ESCROW) : List.of(),
                wa.contains(TAG_AFTER_ESCROW, Tag.TAG_LIST) ? decodeCargoList(wa, TAG_AFTER_ESCROW) : List.of());
    }

    private static CompoundTag encodeLedger(final CargoLedger.LedgerRecord r)
    {
        final CompoundTag rt = new CompoundTag();
        rt.putUUID(TAG_MANIFEST_ID, r.manifestId());
        rt.putString(TAG_CUSTODY, r.custody().name());
        rt.putLong("updatedAt", r.updatedAt());
        final ListTag cargo = new ListTag();
        for (final CargoEntry e : r.cargo())
        {
            final CompoundTag et = new CompoundTag();
            et.putString("item", e.itemId());
            et.putInt("count", e.count());
            if (!e.nbtBase64().isEmpty())
            {
                et.putString("nbt", e.nbtBase64());
            }
            cargo.add(et);
        }
        rt.put("cargo", cargo);
        return rt;
    }

    private static CargoLedger.LedgerRecord decodeLedger(final CompoundTag r, final DeliveryKind kind)
    {
        final UUID id = r.getUUID(TAG_MANIFEST_ID);
        final List<CargoEntry> cargo = new ArrayList<>();
        for (final Tag ct : r.getList("cargo", Tag.TAG_COMPOUND))
        {
            final CompoundTag e = (CompoundTag) ct;
            final CargoEntry entry = new CargoEntry(e.getString("item"), e.getInt("count"), e.getString("nbt"));
            ManifestSerializer.validateEntry(entry);
            cargo.add(entry);
        }
        return new CargoLedger.LedgerRecord(id, kind, cargo,
                CargoLedger.Custody.valueOf(r.getString(TAG_CUSTODY)), r.getLong("updatedAt"));
    }

    private static CompoundTag encodePending(final PendingPhysicalMutation p)
    {
        final CompoundTag t = new CompoundTag();
        t.putUUID(TAG_MANIFEST_ID, p.manifestId());
        t.putString(TAG_OP, p.op());
        t.putString(TAG_DIMENSION, p.dimension());
        t.putString(TAG_LOCATION, p.location().name());
        if (p.pos() != null)
        {
            t.putIntArray(TAG_POS, posArray(p.pos()));
        }
        t.putLong(TAG_CREATED, p.createdAt());
        final ListTag cargo = new ListTag();
        for (final CargoEntry e : p.cargo())
        {
            final CompoundTag et = new CompoundTag();
            et.putString("item", e.itemId());
            et.putInt("count", e.count());
            et.putString("nbt", e.nbtBase64());
            cargo.add(et);
        }
        t.put("cargo", cargo);
        return t;
    }

    private static PendingPhysicalMutation decodePending(final CompoundTag t)
    {
        final List<CargoEntry> cargo = new ArrayList<>();
        for (final Tag ct : t.getList("cargo", Tag.TAG_COMPOUND))
        {
            final CompoundTag e = (CompoundTag) ct;
            final CargoEntry entry = new CargoEntry(e.getString("item"), e.getInt("count"), e.getString("nbt"));
            ManifestSerializer.validateEntry(entry);
            cargo.add(entry);
        }
        return new PendingPhysicalMutation(t.getUUID(TAG_MANIFEST_ID), t.getString(TAG_OP),
                t.getString(TAG_DIMENSION), PhysicalCargo.CargoLocation.valueOf(t.getString(TAG_LOCATION)),
                t.contains(TAG_POS) ? readPos(t, TAG_POS) : null, cargo, t.getLong(TAG_CREATED));
    }

    private static int[] posArray(final RoutePoint p)
    {
        return new int[]{p.x(), p.y(), p.z()};
    }

    private static RoutePoint readPos(final CompoundTag tag, final String key)
    {
        if (!tag.contains(key))
        {
            return null;
        }
        final int[] arr = tag.getIntArray(key);
        return arr.length == 3 ? new RoutePoint(arr[0], arr[1], arr[2]) : null;
    }
}
