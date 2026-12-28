package com.pontozerus.colonylogistics.integration;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.entity.pathfinding.IMinecoloniesNavigator;
import com.minecolonies.api.util.WorldUtil;
import com.minecolonies.core.entity.pathfinding.PathFindingStatus;
import com.minecolonies.core.entity.pathfinding.PathingOptions;
import com.minecolonies.core.entity.pathfinding.navigation.AbstractAdvancedPathNavigate;
import com.minecolonies.core.entity.pathfinding.pathjobs.IDestinationPathJob;
import com.minecolonies.core.entity.pathfinding.pathjobs.PathJobMoveToLocation;
import com.minecolonies.core.entity.pathfinding.pathresults.PathResult;
import com.mojang.logging.LogUtils;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.Optional;

/**
 * Ponte para o pathfinding nativo do MineColonies. Nunca substitui o motor:
 * usa {@link IMinecoloniesNavigator#setPathJob} + {@link PathJobMoveToLocation}
 * com bônus sobre {@code minecolonies:pathblocks} via {@link PathingOptions#withOnPathCost}.
 * <p>
 * Salvaguardas verificadas no bytecode de {@code setPathJob}:
 * <ul>
 *   <li>Nunca despachar para chunk descarregado (com chunk novo+anterior descarregados o MCN executa {@code ourEntity.discard()}).</li>
 *   <li>Nunca pedir distância &gt; 900 blocos de {@code start} (o MCN teleporta para casa e pausa 6000 ticks): pernas longas são fatiadas.</li>
 *   <li>Dedup: não chamar {@code setPathJob} se já há job ativo indo para este alvo (ele cancelaria o path em andamento).</li>
 *   <li>Preservar opções do navegador via {@link PathingOptions#importFrom} (portas/nado não podem ser desligados).</li>
 * </ul>
 */
public final class NavigationBridge
{
    private static final Logger LOGGER = LogUtils.getLogger();
    /** 700 blocos: abaixo do limite de 900 blocos (distSqr 810000) de setPathJob. */
    private static final double MAX_NATIVE_LEG_DISTANCE = 700.0D;
    private static final double MAX_NATIVE_LEG_DIST_SQR = MAX_NATIVE_LEG_DISTANCE * MAX_NATIVE_LEG_DISTANCE;

    private NavigationBridge()
    {
    }

    /** Verifica se o chunk do alvo está carregado sem forçar carregamento. */
    public static boolean isTargetChunkLoaded(final ServerLevel level, final RoutePoint target)
    {
        return level != null && target != null
                && WorldUtil.isBlockLoaded(level, new BlockPos(target.x(), target.y(), target.z()));
    }

    /** Verifica se a entidade do colono está num chunk entity-ticking (capaz de se mover fisicamente). */
    public static boolean isEntityTicking(final ICitizenData citizen)
    {
        return citizen != null && citizen.getEntity()
                .map(e -> WorldUtil.isEntityBlockLoaded(e.level(), e.blockPosition()))
                .orElse(false);
    }

    /**
     * Solicita um trecho ao navegador nativo do colono.
     * Retorna {@code true} se já há um path ativo para este alvo ou se um novo path foi aceito.
     */
    public static boolean dispatchTo(final ServerLevel level, final ICitizenData citizen, final RoutePoint target,
                                     final double onPathCost, final int searchRange)
    {
        if (level == null || citizen == null || target == null || citizen.getEntity().isEmpty())
        {
            return false;
        }
        final AbstractEntityCitizen entity = citizen.getEntity().orElseThrow();
        final AbstractAdvancedPathNavigate nav = entity.getNavigation();
        if (nav == null || !(nav instanceof IMinecoloniesNavigator mcNav))
        {
            return false;
        }
        final BlockPos start = entity.blockPosition();
        final BlockPos targetPos = new BlockPos(target.x(), target.y(), target.z());
        final BlockPos destination = resolveDispatchTarget(level, start, targetPos);
        if (destination == null)
        {
            // Nenhum ponto do segmento está em chunk carregado: nunca chamar setPathJob.
            return false;
        }

        final PathResult current = mcNav.getPathResult();
        if (isActivePathFor(current, nav, start, targetPos, destination))
        {
            return true;
        }

        try
        {
            final PathJobMoveToLocation job = new PathJobMoveToLocation(level, start, destination,
                    Math.max(1, searchRange), entity);
            final PathingOptions options = new PathingOptions();
            if (nav.getPathingOptions() != null)
            {
                options.importFrom(nav.getPathingOptions());
            }
            options.withOnPathCost(onPathCost);
            job.setPathingOptions(options);
            return mcNav.setPathJob(job, destination, 1.0D, true) != null;
        }
        catch (final RuntimeException e)
        {
            LOGGER.warn("ColonyLogistics: falha ao despachar path nativo para {}: {}", destination, e.toString());
            return false;
        }
    }

    /**
     * Escolhe o destino a passar para {@code setPathJob}: o alvo real se estiver a até 700 blocos
     * e em chunk carregado; caso contrário, o ponto mais distante possível ao longo do segmento
     * (sempre a até 700 blocos e em chunk carregado).
     */
    private static BlockPos resolveDispatchTarget(final ServerLevel level, final BlockPos start, final BlockPos targetPos)
    {
        if (start.distSqr(targetPos) <= MAX_NATIVE_LEG_DIST_SQR && WorldUtil.isBlockLoaded(level, targetPos))
        {
            return targetPos;
        }
        final double dx = targetPos.getX() - start.getX();
        final double dy = targetPos.getY() - start.getY();
        final double dz = targetPos.getZ() - start.getZ();
        final double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance < 1.0D)
        {
            return WorldUtil.isBlockLoaded(level, start) ? start : null;
        }
        final double tMax = Math.min(1.0D, MAX_NATIVE_LEG_DISTANCE / distance);
        for (int i = 0; i <= 24; i++)
        {
            final double t = tMax * (1.0D - i / 24.0D);
            final BlockPos candidate = new BlockPos(
                    (int) Math.floor(start.getX() + dx * t),
                    (int) Math.floor(start.getY() + dy * t),
                    (int) Math.floor(start.getZ() + dz * t));
            if (start.distSqr(candidate) <= MAX_NATIVE_LEG_DIST_SQR && WorldUtil.isBlockLoaded(level, candidate))
            {
                return candidate;
            }
        }
        return null;
    }

    private static boolean isActivePathFor(final PathResult current, final AbstractAdvancedPathNavigate nav,
                                           final BlockPos start, final BlockPos targetPos, final BlockPos destination)
    {
        if (current == null || current.getStatus() == null || current.isCancelled() || current.getJob() == null)
        {
            return false;
        }
        final PathFindingStatus status = current.getStatus();
        final boolean active = switch (status)
        {
            case IN_PROGRESS_COMPUTING, CALCULATION_COMPLETE -> true;
            case IN_PROGRESS_FOLLOWING, COMPLETE -> !nav.isDone();
            case CANCELLED -> false;
        };
        if (!active)
        {
            return false;
        }
        if (PathJobMoveToLocation.isJobFor(current.getJob(), destination)
                || PathJobMoveToLocation.isJobFor(current.getJob(), targetPos))
        {
            return true;
        }
        // Perna longa fatiada: se o job ativo já segue por um ponto à frente no mesmo segmento,
        // não cancelar/recalcular o path apenas porque o ponto fatiado avançou com o colono.
        if (current.getJob() instanceof PathJobMoveToLocation
                && current.getJob() instanceof IDestinationPathJob destJob)
        {
            return isAheadOnSegment(start, targetPos, destJob.getDestination());
        }
        return false;
    }

    private static boolean isAheadOnSegment(final BlockPos start, final BlockPos target, final BlockPos point)
    {
        final double dx = target.getX() - start.getX();
        final double dy = target.getY() - start.getY();
        final double dz = target.getZ() - start.getZ();
        final double lenSq = dx * dx + dy * dy + dz * dz;
        if (lenSq < 1.0D)
        {
            return false;
        }
        final double cx = point.getX() - start.getX();
        final double cy = point.getY() - start.getY();
        final double cz = point.getZ() - start.getZ();
        final double dot = cx * dx + cy * dy + cz * dz;
        if (dot <= 1.0D)
        {
            return false;
        }
        final double crossX = cy * dz - cz * dy;
        final double crossY = cz * dx - cx * dz;
        final double crossZ = cx * dy - cy * dx;
        final double crossSq = crossX * crossX + crossY * crossY + crossZ * crossZ;
        return crossSq / lenSq <= 16.0D;
    }

    public static boolean reached(final ICitizenData citizen, final RoutePoint target, final double radius)
    {
        if (citizen == null || target == null)
        {
            return false;
        }
        final Optional<AbstractEntityCitizen> opt = citizen.getEntity();
        if (opt.isEmpty())
        {
            return false;
        }
        final Vec3 pos = opt.get().position();
        return pos.distanceToSqr(target.x() + 0.5D, target.y(), target.z() + 0.5D) <= radius * radius;
    }

    public static void stop(final ICitizenData citizen)
    {
        try
        {
            if (citizen != null)
            {
                citizen.getEntity().ifPresent(e -> e.getNavigation().stop());
            }
        }
        catch (final RuntimeException e)
        {
            LOGGER.debug("ColonyLogistics: stop() ignorado: {}", e.toString());
        }
    }

    /** Diagnóstico do último resultado de pathfinding nativo (sem alterar o motor). */
    public static String describePathResult(final ICitizenData citizen)
    {
        if (citizen == null || citizen.getEntity().isEmpty())
        {
            return "SEM_ENTIDADE";
        }
        if (!(citizen.getEntity().orElseThrow().getNavigation() instanceof IMinecoloniesNavigator mcNav))
        {
            return "SEM_NAVEGADOR_MC";
        }
        final PathResult result = mcNav.getPathResult();
        return result == null ? "SEM_PATH_RESULT" : String.valueOf(result.getStatus());
    }
}
