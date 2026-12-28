package com.pontozerus.colonylogistics.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Plano de trajeto trecho a trecho: [origem, wp1..wpN, destino, origem].
 * Cada trecho é entregue ao pathfinding nativo do MineColonies isoladamente;
 * este domínio apenas calcula o próximo alvo e o índice do trecho.
 */
public final class RoutePlan
{
    private RoutePlan()
    {
    }

    public static List<RoutePoint> build(final RoutePoint origin, final List<RoutePoint> waypoints, final RoutePoint destination)
    {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(waypoints, "waypoints");
        final List<RoutePoint> route = new ArrayList<>();
        route.add(origin);
        route.addAll(waypoints);
        route.add(destination);
        route.add(origin);
        return List.copyOf(route);
    }

    /** Quantidade total de trechos (incluindo o retorno à origem). */
    public static int legCount(final List<RoutePoint> route)
    {
        validate(route);
        return route.size() - 1;
    }

    public static int outboundLegCount(final List<RoutePoint> route)
    {
        validate(route);
        return route.size() - 2;
    }

    /** Alvo do trecho {@code activeLegIndex} (0 = primeiro passo após a origem). */
    public static RoutePoint targetForLeg(final List<RoutePoint> route, final int activeLegIndex)
    {
        validate(route);
        if (activeLegIndex < 0 || activeLegIndex >= legCount(route))
        {
            throw new IllegalArgumentException("Índice de trecho fora de faixa: " + activeLegIndex);
        }
        return route.get(activeLegIndex + 1);
    }

    /** Alvo efetivo considerando o estado do manifesto (RETURNING sempre mira a origem final). */
    public static RoutePoint nextTarget(final DeliveryState state, final List<RoutePoint> route, final int activeLegIndex)
    {
        if (state == DeliveryState.RETURNING)
        {
            return route.get(route.size() - 1);
        }
        return targetForLeg(route, activeLegIndex);
    }

    public static boolean isReturnLeg(final List<RoutePoint> route, final int activeLegIndex)
    {
        return activeLegIndex == legCount(route) - 1;
    }

    /** Avança para o próximo trecho sem ultrapassar o último. */
    public static int advanceLeg(final List<RoutePoint> route, final int activeLegIndex)
    {
        return Math.min(activeLegIndex + 1, legCount(route) - 1);
    }

    /** Distância euclidiana total do plano, útil para estimativa de avanço simulado. */
    public static double totalDistance(final List<RoutePoint> route)
    {
        validate(route);
        double sum = 0.0;
        for (int i = 1; i < route.size(); i++)
        {
            sum += route.get(i - 1).distanceTo(route.get(i));
        }
        return sum;
    }

    private static void validate(final List<RoutePoint> route)
    {
        if (route == null || route.size() < 3)
        {
            throw new IllegalArgumentException("Rota deve conter [origem, destino, origem]");
        }
    }
}
