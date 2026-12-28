package com.pontozerus.colonylogistics.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Transições válidas e idempotentes do ciclo de vida de um manifesto.
 * <p>
 * Regras de segurança:
 * <ul>
 *   <li>Estados terminais são absorventes (nunca saem de DONE/CANCELLED/FAILED).</li>
 *   <li>{@code cancel} só é permitido antes da entrega final e libera a carga para
 *       restituição; após {@link DeliveryState#RETURNING} o cancelamento é rejeitado.</li>
 *   <li>Morte do colono leva a {@link DeliveryState#RECOVERABLE} sem perder a carga.</li>
 * </ul>
 */
public final class DeliveryStateMachine
{
    private static final Map<DeliveryState, Set<DeliveryState>> TRANSITIONS = new EnumMap<>(DeliveryState.class);

    static
    {
        TRANSITIONS.put(DeliveryState.PREPARING, EnumSet.of(
                DeliveryState.OUTBOUND, DeliveryState.PICKUP_TRAVEL, DeliveryState.CANCELLED, DeliveryState.FAILED));
        TRANSITIONS.put(DeliveryState.OUTBOUND, EnumSet.of(
                DeliveryState.DELIVERING, DeliveryState.RECOVERABLE, DeliveryState.CANCELLED, DeliveryState.FAILED));
        TRANSITIONS.put(DeliveryState.PICKUP_TRAVEL, EnumSet.of(
                DeliveryState.DELIVERING, DeliveryState.RECOVERABLE, DeliveryState.CANCELLED, DeliveryState.FAILED));
        TRANSITIONS.put(DeliveryState.DELIVERING, EnumSet.of(
                DeliveryState.RETURNING, DeliveryState.RECOVERABLE, DeliveryState.CANCELLED, DeliveryState.FAILED));
        TRANSITIONS.put(DeliveryState.RETURNING, EnumSet.of(
                DeliveryState.DONE, DeliveryState.RECOVERABLE, DeliveryState.FAILED));
        TRANSITIONS.put(DeliveryState.RECOVERABLE, EnumSet.of(
                DeliveryState.PREPARING, DeliveryState.CANCELLED, DeliveryState.FAILED));
        TRANSITIONS.put(DeliveryState.DONE, EnumSet.noneOf(DeliveryState.class));
        TRANSITIONS.put(DeliveryState.CANCELLED, EnumSet.noneOf(DeliveryState.class));
        TRANSITIONS.put(DeliveryState.FAILED, EnumSet.noneOf(DeliveryState.class));
    }

    private DeliveryStateMachine()
    {
    }

    public static boolean canTransition(final DeliveryState from, final DeliveryState to)
    {
        return from == to || TRANSITIONS.get(from).contains(to);
    }

    /** Aplica uma transição, atualizando {@code updatedAt}. Transição idempotente retorna o mesmo manifesto. */
    public static DeliveryManifest transition(final DeliveryManifest manifest, final DeliveryState target,
                                              final long now, final String error)
    {
        if (!canTransition(manifest.getState(), target))
        {
            throw new IllegalStateException("Transição inválida: " + manifest.getState() + " -> " + target
                    + " (manifesto " + manifest.getId() + ")");
        }
        if (manifest.getState() == target)
        {
            return manifest;
        }
        return manifest.toBuilder()
                .state(target)
                .lastError(error == null ? "" : error)
                .timestamps(manifest.getCreatedAt(), now, manifest.getLastProgressTick())
                .build();
    }

    public static DeliveryManifest transition(final DeliveryManifest manifest, final DeliveryState target, final long now)
    {
        return transition(manifest, target, now, "");
    }

    /**
     * Morte do colono: preserva carga e marca recuperação.
     * Se a entrega já foi concluída ({@link DeliveryState#RETURNING}), a carga não é
     * reprocessada: apenas se limpa o colono para que outro conclua o retorno.
     */
    public static DeliveryManifest onCourierDeath(final DeliveryManifest manifest, final RoutePoint deathPos, final long now)
    {
        if (manifest.isTerminal())
        {
            return manifest;
        }
        final boolean cargoAlreadyDelivered = manifest.getState() == DeliveryState.RETURNING;
        return manifest.toBuilder()
                .state(cargoAlreadyDelivered ? DeliveryState.RETURNING : DeliveryState.RECOVERABLE)
                .courier(null, null)
                .deathPos(deathPos)
                .lastError(cargoAlreadyDelivered ? "courier_died_after_delivery" : "courier_died")
                .timestamps(manifest.getCreatedAt(), now, manifest.getLastProgressTick())
                .build();
    }

    /** Cancelamento seguro: permitido apenas antes da entrega final. */
    public static DeliveryManifest cancel(final DeliveryManifest manifest, final long now)
    {
        if (manifest.isTerminal())
        {
            if (manifest.getState() == DeliveryState.CANCELLED)
            {
                return manifest;
            }
            throw new IllegalStateException("Manifesto já está em estado terminal: " + manifest.getState());
        }
        if (!manifest.getState().isBeforeFinalDelivery())
        {
            throw new IllegalStateException("Cancelamento após entrega final não é permitido no estado " + manifest.getState());
        }
        return transition(manifest, DeliveryState.CANCELLED, now, "cancelled");
    }
}
