package com.pontozerus.colonylogistics.integration;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.jobs.ModJobs;

import java.util.Set;

/**
 * Seleção restrita a estafetas ({@code minecolonies:deliveryman}) do MineColonies.
 * Nunca usa cidadãos sem trabalho nem outro cargo.
 */
public final class CourierSelection
{
    private CourierSelection()
    {
    }

    public static boolean isDeliveryman(final ICitizenData citizen)
    {
        return citizen != null
                && citizen.getJob() != null
                && citizen.getJob().getJobRegistryEntry() != null
                && ModJobs.DELIVERY_ID.equals(citizen.getJob().getJobRegistryEntry().getKey());
    }

    /** Escolhe um estafeta livre com entidade carregada na colônia de origem. */
    public static ICitizenData requireDeliveryman(final IColony origin)
    {
        return requireDeliveryman(origin, Set.of());
    }

    /**
     * Escolhe um estafeta que não esteja alocado em outro manifesto ativo
     * ({@code excludedCitizenIds}), evitando roubar o colono de outra entrega.
     */
    public static ICitizenData requireDeliveryman(final IColony origin, final Set<Integer> excludedCitizenIds)
    {
        final Set<Integer> excluded = excludedCitizenIds == null ? Set.of() : excludedCitizenIds;
        ICitizenData fallback = null;
        if (origin != null)
        {
            for (final ICitizenData citizen : origin.getCitizenManager().getCitizens())
            {
                if (!isDeliveryman(citizen) || excluded.contains(citizen.getId()))
                {
                    continue;
                }
                if (citizen.getEntity().isPresent())
                {
                    return citizen;
                }
                if (fallback == null)
                {
                    fallback = citizen;
                }
            }
        }
        if (fallback != null)
        {
            return fallback;
        }
        throw new IllegalStateException("Colônia de origem não possui estafeta (Deliveryman) livre");
    }
}
