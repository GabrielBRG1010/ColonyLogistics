package com.pontozerus.colonylogistics.domain;

/**
 * Tipo de operação logística. Em ambas as variantes a carga viaja do ponto de
 * origem ao destino e o colono retorna à colônia de origem ao final.
 * <ul>
 *   <li>{@code SEND}: a carga é retirada da Warehouse de origem e entregue na Warehouse de destino.</li>
 *   <li>{@code PICKUP}: o colono vai até a Warehouse de destino, retira a carga solicitada e a entrega
 *       na Warehouse de origem.</li>
 * </ul>
 */
public enum DeliveryKind
{
    SEND,
    PICKUP
}
