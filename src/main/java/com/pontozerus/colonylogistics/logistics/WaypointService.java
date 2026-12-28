package com.pontozerus.colonylogistics.logistics;

import com.minecolonies.api.colony.IColony;
import com.pontozerus.colonylogistics.config.ColonyLogisticsConfig;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Seleciona waypoints reais do sistema de estradas do MineColonies
 * ({@link IColony#getWayPoints()}, tag {@code minecolonies:pathblocks}) ao longo
 * do segmento origem → destino, ordenando-os para o trajeto trecho a trecho.
 */
public final class WaypointService
{
    private WaypointService()
    {
    }

    public static List<RoutePoint> select(final IColony origin, final RoutePoint from, final RoutePoint to)
    {
        if (origin == null)
        {
            return List.of();
        }
        final double segX = to.x() - from.x();
        final double segZ = to.z() - from.z();
        final double segLenSq = segX * segX + segZ * segZ;
        final int limit = ColonyLogisticsConfig.maxWaypoints.get();
        if (segLenSq < 1.0D || limit <= 0)
        {
            return List.of();
        }
        final List<Candidate> candidates = new ArrayList<>();
        for (final Map.Entry<BlockPos, ?> entry : origin.getWayPoints().entrySet())
        {
            final BlockPos pos = entry.getKey();
            final double vx = pos.getX() - from.x();
            final double vz = pos.getZ() - from.z();
            final double t = (vx * segX + vz * segZ) / segLenSq;
            if (t <= 0.05D || t >= 0.95D)
            {
                continue;
            }
            final double projX = from.x() + t * segX;
            final double projZ = from.z() + t * segZ;
            final double lateral = Math.hypot(pos.getX() - projX, pos.getZ() - projZ);
            if (lateral > 12.0D)
            {
                continue;
            }
            candidates.add(new Candidate(t, lateral, new RoutePoint(pos.getX(), pos.getY(), pos.getZ())));
        }
        candidates.sort(Comparator.comparingDouble(Candidate::t).thenComparingDouble(Candidate::lateral));
        final List<RoutePoint> result = new ArrayList<>();
        final double minSpacing = Math.sqrt(segLenSq) / (limit + 1);
        RoutePoint last = from;
        for (final Candidate c : candidates)
        {
            if (result.size() >= limit)
            {
                break;
            }
            if (c.point().distanceTo(last) < minSpacing * 0.5D)
            {
                continue;
            }
            result.add(c.point());
            last = c.point();
        }
        return List.copyOf(result);
    }

    private record Candidate(double t, double lateral, RoutePoint point)
    {
    }
}
