package com.pontozerus.colonylogistics.network;

import com.pontozerus.colonylogistics.domain.DeliveryKind;
import com.pontozerus.colonylogistics.domain.DeliveryState;

import java.util.UUID;

/** Resumo de um manifesto em andamento exibido na aba da Warehouse. */
public record WarehouseActiveEntry(UUID manifestId, DeliveryKind kind, DeliveryState state,
                                   int originColonyId, int destColonyId,
                                   String itemSummary, int totalItems, String courier)
{
}
