package com.pontozerus.colonylogistics.logistics;

import com.pontozerus.colonylogistics.config.ColonyLogisticsConfig;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import net.minecraft.server.level.ServerLevel;

/**
 * Política para chunks descarregados: {@code SIMULATED_ADVANCE}, sem tickets de chunk
 * permanentes. O progresso é estimado por distância/tempo e a mutação de TE é
 * registrada como pendência até o chunk carregar.
 */
public final class ChunkPolicy
{
    private ChunkPolicy()
    {
    }

    public static boolean isLoaded(final ServerLevel level, final RoutePoint p)
    {
        return level.hasChunk(p.x() >> 4, p.z() >> 4);
    }

    public static boolean simulateUnloaded()
    {
        return ColonyLogisticsConfig.unloadedBehavior.get() == ColonyLogisticsConfig.UnloadedBehavior.SIMULATED_ADVANCE;
    }

    /** Avanço simulado acumulado em blocos para um intervalo de ticks. */
    public static double simulatedDistance(final long elapsedTicks, final TransportMode mode)
    {
        return Math.max(0L, elapsedTicks) * mode.simulatedBlocksPerTick();
    }
}
