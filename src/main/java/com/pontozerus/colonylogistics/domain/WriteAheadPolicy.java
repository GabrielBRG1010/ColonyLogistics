package com.pontozerus.colonylogistics.domain;

import java.util.List;
import java.util.Set;

/**
 * Política pura de decisão de write-ahead (sem {@code net.minecraft}, entidades ou SavedData).
 * <p>
 * Princípios (revisão A3):
 * <ul>
 *   <li>Operações cuja ação física NUNCA move itens de inventário (apenas estado lógico, IA,
 *       path job ou liberação sem inserção física) podem ser concluídas por {@code commit} de
 *       forma segura independentemente de chunks carregados, desde que o escrow antes/depois
 *       seja idêntico e não exista carga {@code inFlight}.</li>
 *   <li>Uma transação cujos dados persistidos em {@code manifests}/{@code ledger}/escrow já
 *       correspondem integralmente a {@code after} já sofreu commit (resto de flush antigo com
 *       a tag WA ainda presente): re-commit é idempotente e apenas limpa o write-ahead.</li>
 *   <li>Operações que movem itens fisicamente em inventários NUNCA são adivinhadas com chunk
 *       descarregado ou observação ambígua com delta de custódia: ficam pendentes para nova
 *       tentativa periódica, sem congelar o tick dos demais manifestos.</li>
 * </ul>
 */
public final class WriteAheadPolicy
{
    public enum Action
    {
        COMMIT,
        ROLLBACK,
        RECOVER_IN_FLIGHT,
        KEEP_PENDING
    }

    /** Ação não toca em inventários: reserva lógica de carga que permanece na Warehouse de origem. */
    public static final String OP_CREATE_RESERVE = "CREATE_RESERVE";
    /** Ação não toca em inventários: reserva lógica de coleta futura (carga permanece no destino). */
    public static final String OP_CREATE_CLAIM = "CREATE_CLAIM";
    /** Ação apenas despacha navegação / para path job; custódia permanece CLAIMED_AT_DESTINATION. */
    public static final String OP_DISPATCH_PICKUP = "DISPATCH_PICKUP";
    /** Ação apenas limpa/altera estado lógico do manifesto ou restaura IA do colono (nunca move itens). */
    public static final String OP_CLEAR_COURIER = "CLEAR_COURIER";
    /** Ação apenas recoloca manifesto em PREPARING e restaura IA do colono. */
    public static final String OP_RECOVER_REASSIGN = "RECOVER_REASSIGN";
    /** Ação apenas conclui retorno (custódia já DELIVERED_TO_TARGET) e restaura IA nativa. */
    public static final String OP_COMPLETE_DONE = "COMPLETE_DONE";
    /** Ação apenas libera registro/custódia e restaura IA (nunca insere nem extrai itens fisicamente). */
    public static final String OP_CANCEL_RELEASE = "CANCEL_RELEASE";

    private static final Set<String> NON_PHYSICAL_OPS = Set.of(
            OP_CREATE_RESERVE,
            OP_CREATE_CLAIM,
            OP_DISPATCH_PICKUP,
            OP_CLEAR_COURIER,
            OP_RECOVER_REASSIGN,
            OP_COMPLETE_DONE,
            OP_CANCEL_RELEASE);

    private WriteAheadPolicy()
    {
    }

    public static boolean isKnownNonPhysicalOp(final String op)
    {
        return op != null && NON_PHYSICAL_OPS.contains(op);
    }

    /**
     * Uma especificação só é tratada como não física se o {@code op} estiver na lista conhecida
     * E a estrutura confirmar ausência de carga in-flight e invariância do escrow durável.
     * A checagem estrutural evita que um nome de op reutilizado por engano com delta de escrow
     * seja confirmado sem evidência física.
     */
    public static boolean isNonPhysicalMutation(final String op,
                                                final List<CargoEntry> inFlight,
                                                final List<CargoEntry> beforeEscrow,
                                                final List<CargoEntry> afterEscrow)
    {
        return isKnownNonPhysicalOp(op)
                && inFlight.isEmpty()
                && sameCargo(beforeEscrow, afterEscrow);
    }

    /**
     * Decide o destino de um write-ahead.
     *
     * @param alreadyCommitted     manifesto, registro de ledger e escrow persistidos já são iguais a {@code after}/{@code afterEscrow}
     * @param anyUnknown           há contêiner físico relevante em chunk descarregado, sem posição ou de dimensão divergente
     * @param matchesBefore        observação física (com escrow {@code beforeEscrow}) corresponde exatamente ao estado {@code before}
     * @param matchesAfter         observação física (com escrow {@code afterEscrow} + {@code inFlight}) corresponde exatamente ao estado {@code after}
     * @param canRecoverInFlight   existe callback capaz de creditar carga in-flight no escrow durável
     */
    public static Action decide(final String op,
                                final DeliveryManifest before,
                                final CargoLedger.LedgerRecord beforeLedger,
                                final DeliveryManifest after,
                                final CargoLedger.LedgerRecord afterLedger,
                                final List<CargoEntry> inFlight,
                                final List<CargoEntry> beforeEscrow,
                                final List<CargoEntry> afterEscrow,
                                final boolean alreadyCommitted,
                                final boolean anyUnknown,
                                final boolean matchesBefore,
                                final boolean matchesAfter,
                                final boolean canRecoverInFlight)
    {
        if (after == null || afterLedger == null)
        {
            return Action.KEEP_PENDING;
        }

        // Commit já persistido no SavedData principal (ex.: flush antigo antes de limpar writeAhead):
        // não depende de chunks carregados nem de observação física externa.
        if (alreadyCommitted && inFlight.isEmpty())
        {
            return Action.COMMIT;
        }

        // Nenhum item é movido pela ação e o escrow durável não muda: commit é sempre seguro.
        if (isNonPhysicalMutation(op, inFlight, beforeEscrow, afterEscrow))
        {
            return Action.COMMIT;
        }

        if (anyUnknown)
        {
            // Nunca adivinhar mutação física com contêiner desconhecido (risco de duplicar/perder).
            return Action.KEEP_PENDING;
        }

        if (matchesAfter && !matchesBefore)
        {
            return Action.COMMIT;
        }
        if (matchesBefore && !matchesAfter)
        {
            return Action.ROLLBACK;
        }
        if (matchesBefore)
        {
            // matchesBefore == matchesAfter sobre os mesmos snapshots com o mesmo escrow:
            // a observação física exata é idêntica nos dois estados (nenhuma item muda de lugar).
            if (inFlight.isEmpty() && sameCargo(beforeEscrow, afterEscrow))
            {
                return Action.COMMIT;
            }
            return Action.KEEP_PENDING;
        }

        // Nem antes nem depois: pode haver carga in-flight recuperável no escrow durável.
        if (!inFlight.isEmpty() && canRecoverInFlight)
        {
            return Action.RECOVER_IN_FLIGHT;
        }
        return Action.KEEP_PENDING;
    }

    private static boolean sameCargo(final List<CargoEntry> a, final List<CargoEntry> b)
    {
        return CargoEntry.merge(a == null ? List.of() : a)
                .equals(CargoEntry.merge(b == null ? List.of() : b));
    }
}
