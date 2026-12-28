package com.pontozerus.colonylogistics.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RoutePlanTest
{
    @Test
    void buildsOriginWaypointsDestinationReturnAndCalculatesLegs()
    {
        final RoutePoint origin = new RoutePoint(0, 64, 0);
        final RoutePoint dest = new RoutePoint(20, 64, 10);
        final List<RoutePoint> route = RoutePlan.build(origin,
                List.of(new RoutePoint(8, 64, 0), new RoutePoint(16, 64, 6)), dest);

        assertEquals(List.of(origin, new RoutePoint(8, 64, 0), new RoutePoint(16, 64, 6), dest, origin), route);
        assertEquals(4, RoutePlan.legCount(route));
        assertEquals(3, RoutePlan.outboundLegCount(route));
        assertEquals(new RoutePoint(8, 64, 0), RoutePlan.targetForLeg(route, 0));
        assertEquals(dest, RoutePlan.targetForLeg(route, 2));
        assertEquals(origin, RoutePlan.targetForLeg(route, 3));
        assertTrue(RoutePlan.isReturnLeg(route, 3));
        assertFalse(RoutePlan.isReturnLeg(route, 2));
        assertEquals(origin, RoutePlan.nextTarget(DeliveryState.RETURNING, route, 1));
        assertEquals(3, RoutePlan.advanceLeg(route, 99));
    }

    @Test
    void rejectsDegenerateRoutes()
    {
        final RoutePoint p = new RoutePoint(0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> RoutePlan.legCount(List.of(p, p)));
        final List<RoutePoint> route = RoutePlan.build(p, List.of(), new RoutePoint(2, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> RoutePlan.targetForLeg(route, -1));
        assertThrows(IllegalArgumentException.class, () -> RoutePlan.targetForLeg(route, 3));
    }
}
