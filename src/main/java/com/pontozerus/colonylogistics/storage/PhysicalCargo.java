package com.pontozerus.colonylogistics.storage;

import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.domain.RoutePoint;

import java.util.List;
import java.util.Objects;

/**
 * Observação física de carga em um contêiner/dimensão específicos, usada na
 * reconciliação no boot. Sem localização, duas operações diferentes (origem vs.
 * destino) seriam indistinguíveis e poderiam causar auto-rollback falso.
 */
public record PhysicalCargo(String dimension, CargoLocation location, RoutePoint pos, List<CargoEntry> cargo, boolean known)
{
    public enum CargoLocation
    {
        ORIGIN_WAREHOUSE,
        DEST_WAREHOUSE,
        COURIER,
        /** Chunk descarregado, TE inacessível ou colono sem entidade carregada: NÃO é vazio. */
        UNKNOWN
    }

    public PhysicalCargo
    {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(location, "location");
        cargo = CargoEntry.merge(cargo);
    }

    public static PhysicalCargo of(final String dimension, final CargoLocation location, final RoutePoint pos,
                                   final List<CargoEntry> cargo)
    {
        return new PhysicalCargo(dimension, location, pos, cargo, true);
    }

    public static PhysicalCargo unknown(final String dimension, final CargoLocation location)
    {
        return new PhysicalCargo(dimension, location, null, List.of(), false);
    }

    public boolean matches(final String expectedDimension, final CargoLocation expectedLocation,
                           final RoutePoint expectedPos, final List<CargoEntry> expectedCargo)
    {
        return known
                && dimension.equals(expectedDimension)
                && location == expectedLocation
                && (expectedPos == null || pos == null || pos.equals(expectedPos))
                && this.cargo.equals(CargoEntry.merge(expectedCargo));
    }
}
