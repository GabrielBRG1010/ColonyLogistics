package com.pontozerus.colonylogistics.integration;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.entity.ai.ITickingStateAI;
import com.minecolonies.api.entity.citizen.citizenhandlers.ICitizenJobHandler;
import com.minecolonies.core.colony.buildings.AbstractBuilding;
import com.minecolonies.core.colony.jobs.JobDeliveryman;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Map;

/**
 * Suspende temporariamente a IA de trabalho nativa do estafeta durante um transporte
 * Colony Logistics, usando a API pública {@link ICitizenJobHandler#setWorkAI}.
 * <p>
 * O motor de pathfinding não é substituído: {@link NavigationBridge} continua usando
 * {@code IMinecoloniesNavigator.setPathJob} + {@code PathJobMoveToLocation}. A IA
 * substituta estende {@link AbstractEntityAIBasic} porque há casts nativos sem guarda
 * ({@code EntityCitizen.interact}, {@code CitizenAI}, {@code AbstractJob.getWorkerAI}).
 * {@code tick()} é noop (não emite ordens nem cancela o path job) e {@code canGoIdle()}
 * herdado retorna {@code false} (mantém o colono em WORK/WORKING).
 */
public final class CourierAiSuspension
{
    private static final Logger LOGGER = LogUtils.getLogger();
    // citizen.getId() e sequencial POR COLONIA (CitizenManager.topCitizenId): precisa da chave composta.
    private static final Map<String, SavedAi> ORIGINAL_AI = new HashMap<>();

    private CourierAiSuspension()
    {
    }

    private record SavedAi(int entityId, ITickingStateAI ai)
    {
    }

    private static int colonyIdOf(final ICitizenData citizen)
    {
        if (citizen.getColony() != null)
        {
            return citizen.getColony().getID();
        }
        if (citizen.getEntity().isPresent())
        {
            return citizen.getEntity().orElseThrow().getCitizenColonyHandler().getColonyId();
        }
        return Integer.MIN_VALUE;
    }

    private static String key(final int colonyId, final int citizenId)
    {
        return colonyId + ":" + citizenId;
    }

    /**
     * Troca a IA de trabalho por um noop; idempotente.
     * Exige {@code JobDeliveryman}, entidade carregada e {@code workBuilding instanceof AbstractBuilding}
     * (precondição do construtor de {@link AbstractEntityAIBasic}, que caso contrário chama {@code setJob(null)}).
     */
    public static boolean suspend(final ICitizenData citizen)
    {
        if (citizen == null || citizen.getEntity().isEmpty() || citizen.getEntity().orElseThrow().isDeadOrDying()
                || !(citizen.getJob() instanceof JobDeliveryman job)
                || !(citizen.getWorkBuilding() instanceof AbstractBuilding))
        {
            return false;
        }
        final String key = key(colonyIdOf(citizen), citizen.getId());
        final ICitizenJobHandler handler = citizen.getEntity().orElseThrow().getCitizenJobHandler();
        final ITickingStateAI current = handler.getWorkAI();
        if (current instanceof TransportWorkerAI)
        {
            return true;
        }
        try
        {
            // Construir ANTES de alterar o handler: se o construtor falhar, nada é mutado.
            final TransportWorkerAI replacement = new TransportWorkerAI(job);
            if (current != null)
            {
                ORIGINAL_AI.put(key, new SavedAi(citizen.getEntity().orElseThrow().getId(), current));
            }
            else
            {
                ORIGINAL_AI.remove(key);
            }
            handler.setWorkAI(replacement);
            return true;
        }
        catch (final RuntimeException e)
        {
            ORIGINAL_AI.remove(key);
            LOGGER.warn("ColonyLogistics: não foi possível suspender a IA do estafeta {}: {}",
                    citizen.getId(), e.toString());
            return false;
        }
    }

    /** Restaura a IA de trabalho nativa; idempotente e sem vazar referências de entidades antigas. */
    public static void restore(final ICitizenData citizen)
    {
        if (citizen == null)
        {
            return;
        }
        final SavedAi saved = ORIGINAL_AI.remove(key(colonyIdOf(citizen), citizen.getId()));
        if (citizen.getEntity().isEmpty() || citizen.getEntity().orElseThrow().isDeadOrDying()
                || citizen.getJob() == null)
        {
            return;
        }
        final ICitizenJobHandler handler = citizen.getEntity().orElseThrow().getCitizenJobHandler();
        if (!(handler.getWorkAI() instanceof TransportWorkerAI))
        {
            return;
        }
        try
        {
            final int currentEntityId = citizen.getEntity().orElseThrow().getId();
            if (saved != null && saved.entityId() == currentEntityId)
            {
                // Mesma entidade: a IA original ainda referencia o worker atual.
                handler.setWorkAI(saved.ai());
            }
            else if (citizen.getWorkBuilding() instanceof AbstractBuilding)
            {
                // Entidade recriada ou sem IA original em memória: recria IA vinculada à entidade atual.
                citizen.getJob().createAI();
            }
            else
            {
                // Sem building válido: deixa null (CitizenAI trata workAI nulo sem NPE).
                handler.setWorkAI(null);
            }
            citizen.getJob().resetAI();
        }
        catch (final RuntimeException e)
        {
            LOGGER.warn("ColonyLogistics: falha ao restaurar IA nativa do estafeta {}: {}", citizen.getId(), e.toString());
            try
            {
                if (handler.getWorkAI() instanceof TransportWorkerAI)
                {
                    handler.setWorkAI(null);
                }
            }
            catch (final RuntimeException ignored)
            {
                // melhor esforço: nunca propaga falha de restauração para a transação
            }
        }
    }

    /** Remove referência salva sem restaurar IA (usado somente após confirmar que é o estafeta alocado). */
    public static void forget(final int colonyId, final int citizenId)
    {
        ORIGINAL_AI.remove(key(colonyId, citizenId));
    }

    public static void clearAll()
    {
        ORIGINAL_AI.clear();
    }

    public static boolean isSuspended(final ICitizenData citizen)
    {
        return citizen != null && citizen.getEntity().isPresent()
                && citizen.getEntity().orElseThrow().getCitizenJobHandler().getWorkAI() instanceof TransportWorkerAI;
    }

    /** IA noop: não executa lógica de trabalho e não pode ir para idle. */
    private static final class TransportWorkerAI extends AbstractEntityAIBasic<JobDeliveryman, AbstractBuilding>
    {
        private TransportWorkerAI(final JobDeliveryman job)
        {
            super(job);
        }

        @Override
        public Class<AbstractBuilding> getExpectedBuildingClass()
        {
            return AbstractBuilding.class;
        }

        @Override
        public void tick()
        {
            // noop intencional: o deslocamento é conduzido por NavigationBridge (pathfinding nativo)
        }
    }
}
