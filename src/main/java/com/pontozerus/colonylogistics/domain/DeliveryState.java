package com.pontozerus.colonylogistics.domain;

/**
 * Estados do ciclo de vida de um manifesto de carga.
 * <p>
 * Estados terminais: {@link #DONE}, {@link #CANCELLED}, {@link #FAILED}.
 */
public enum DeliveryState
{
    /** Manifesto criado e carga reservada; aguardando escalação de colono. */
    PREPARING,
    /** SEND: colono a caminho da colônia de destino com a carga. */
    OUTBOUND,
    /** PICKUP: colono a caminho da colônia de destino para retirar a carga. */
    PICKUP_TRAVEL,
    /** Colono no destino, executando entrega (SEND) ou coleta (PICKUP). */
    DELIVERING,
    /** Entrega/coleta concluída; colono retornando à colônia de origem. */
    RETURNING,
    /** Colono morto ou trajeto irrecuperável; carga preservada e aguardando reescalação. */
    RECOVERABLE,
    /** Ciclo concluído com sucesso (carga entregue e colono de volta). */
    DONE,
    /** Cancelado antes da entrega final; carga restituída sem duplicação. */
    CANCELLED,
    /** Falha irrecuperável declarada por política/configuração. */
    FAILED;

    public boolean isTerminal()
    {
        return this == DONE || this == CANCELLED || this == FAILED;
    }

    /** Indica se a carga ainda não foi transferida para a Warehouse de destino. */
    public boolean isBeforeFinalDelivery()
    {
        return this == PREPARING || this == OUTBOUND || this == PICKUP_TRAVEL || this == DELIVERING || this == RECOVERABLE;
    }
}
