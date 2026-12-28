package com.pontozerus.colonylogistics.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Resumo durável de uma entrega concluída (sem {@code ItemStack}), usado no histórico
 * da aba da Warehouse. Uma entrada representa um item de um manifesto concluído;
 * a direção (ENVIADO / RECEBIDO) é calculada a partir da colônia que abre a aba.
 */
public record DeliveryHistoryEntry(UUID manifestId, DeliveryKind kind, DeliveryState state,
                                   int originColonyId, int destColonyId,
                                   String itemId, int count, long timestamp)
{
    public DeliveryHistoryEntry
    {
        Objects.requireNonNull(manifestId, "manifestId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(itemId, "itemId");
        if (itemId.isBlank() || count <= 0)
        {
            throw new IllegalArgumentException("Entrada de histórico inválida");
        }
    }

    /** ENVIADO se esta colônia originou a carga, RECEBIDO se foi a destinatária final. */
    public String directionFor(final int colonyId)
    {
        final boolean originated = kind == DeliveryKind.SEND
                ? originColonyId == colonyId : destColonyId == colonyId;
        return originated ? "ENVIADO" : "RECEBIDO";
    }

    /** Colônia contraparte da operação na perspectiva de {@code colonyId}. */
    public int peerColonyFor(final int colonyId)
    {
        return directionFor(colonyId).equals("ENVIADO")
                ? (kind == DeliveryKind.SEND ? destColonyId : originColonyId)
                : (kind == DeliveryKind.SEND ? originColonyId : destColonyId);
    }

    public boolean involves(final int colonyId)
    {
        return originColonyId == colonyId || destColonyId == colonyId;
    }
}
