package com.pontozerus.colonylogistics.logistics;

import com.pontozerus.colonylogistics.domain.CargoEntry;

import java.util.List;

/**
 * Abstração escalável de modal de transporte. Nível 1 ({@link FootTransportMode}) é
 * funcional no MVP; Nível 2 (mula/baú) e Nível 3 (cavalo) serão plugáveis sem
 * alterar o núcleo de estados, ledger ou SavedData.
 */
public interface TransportMode
{
    String id();

    /** Capacidade máxima em unidades de itens por viagem (Integer.MAX_VALUE = sem limite). */
    int capacity();

    /** Velocidade de avanço simulado em blocos por tick quando o chunk está descarregado. */
    double simulatedBlocksPerTick();

    /** Raio de chegada ao alvo em blocos. */
    double arrivalRadius();

    default boolean canCarry(final List<CargoEntry> cargo)
    {
        return CargoEntry.totalCount(cargo) <= capacity();
    }
}
