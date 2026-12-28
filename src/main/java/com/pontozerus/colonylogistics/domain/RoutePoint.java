package com.pontozerus.colonylogistics.domain;

/** Coordenada de rota (equivalente a BlockPos no domínio puro). */
public record RoutePoint(int x, int y, int z)
{
    public double distanceTo(final RoutePoint other)
    {
        final double dx = x - other.x;
        final double dy = y - other.y;
        final double dz = z - other.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public int manhattanTo(final RoutePoint other)
    {
        return Math.abs(x - other.x) + Math.abs(y - other.y) + Math.abs(z - other.z);
    }
}
