package com.nextrade.settlement.saga;

import com.nextrade.common.event.TradeExecuted;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Settles one trade as a saga: four steps across accounts with no shared transaction.
 *
 * <pre>
 *   1. debit  buyer  cash     } compensatable: if anything fails, these are undone
 *   2. debit  seller shares   }
 *   ----------------------------- pivot: past here we only go forward
 *   3. credit seller cash     } retried until they succeed (idempotent by opId)
 *   4. credit buyer  shares   }
 * </pre>
 *
 * <p><b>Why this order.</b> Debits can fail for business reasons (no money, no shares) and are
 * safe to reverse: giving money back can never fail for lack of funds. Credits are the
 * opposite: they cannot fail for business reasons, but reversing one could (the recipient may
 * already have spent it). So credits come last and are retried forward instead of undone.
 *
 * <p><b>Failure handling.</b> Transient errors (timeouts, lost acks) are retried with the same
 * opId, which the gateway treats as idempotent. Business errors are not retried.
 *
 * <p><b>Duplicates.</b> The same {@code tradeId} is processed at most once; a redelivery returns
 * {@link SettlementResult#DUPLICATE}. This map is in memory: after a restart it is empty, so
 * production needs it persisted (see DECISIONS.md, "known gaps").
 */
public class SettlementSaga {

    private static final int DEBIT_ATTEMPTS = 5;
    private static final int CREDIT_ATTEMPTS = 20;
    private static final int UNDO_ATTEMPTS = 10;

    private final AccountGateway gateway;
    private final Map<UUID, Boolean> handled = new ConcurrentHashMap<>();

    public SettlementSaga(AccountGateway gateway) {
        this.gateway = gateway;
    }

    public SettlementResult settle(TradeExecuted trade) {
        if (handled.putIfAbsent(trade.tradeId(), Boolean.TRUE) != null) {
            return SettlementResult.DUPLICATE;
        }

        String id = trade.tradeId().toString();
        BigDecimal value = trade.executionPrice().multiply(BigDecimal.valueOf(trade.quantityFilled()));
        String buyerCashDebit = id + ":buyer-cash-debit";
        String sellerSharesDebit = id + ":seller-shares-debit";
        String sellerCashCredit = id + ":seller-cash-credit";
        String buyerSharesCredit = id + ":buyer-shares-credit";

        // Record each debit BEFORE issuing it: after a timeout we cannot know if it ran, so the
        // failed step itself must be undone too (undo is safe on an op that never applied).
        List<String> attemptedDebits = new ArrayList<>();
        try {
            attemptedDebits.add(buyerCashDebit);
            retry(DEBIT_ATTEMPTS, () ->
                    gateway.debitCash(trade.buyerAccountId(), value, buyerCashDebit));

            attemptedDebits.add(sellerSharesDebit);
            retry(DEBIT_ATTEMPTS, () ->
                    gateway.debitShares(trade.sellerAccountId(), trade.symbol(),
                            trade.quantityFilled(), sellerSharesDebit));
        } catch (RuntimeException e) {
            return compensate(attemptedDebits)
                    ? SettlementResult.REJECTED_COMPENSATED
                    : SettlementResult.STUCK;
        }

        try {
            retry(CREDIT_ATTEMPTS, () ->
                    gateway.creditCash(trade.sellerAccountId(), value, sellerCashCredit));
            retry(CREDIT_ATTEMPTS, () ->
                    gateway.creditShares(trade.buyerAccountId(), trade.symbol(),
                            trade.quantityFilled(), buyerSharesCredit));
        } catch (RuntimeException e) {
            return SettlementResult.STUCK;
        }
        return SettlementResult.SETTLED;
    }

    private boolean compensate(List<String> attemptedDebits) {
        boolean allUndone = true;
        for (int i = attemptedDebits.size() - 1; i >= 0; i--) {
            String opId = attemptedDebits.get(i);
            try {
                retry(UNDO_ATTEMPTS, () -> gateway.undo(opId));
            } catch (RuntimeException e) {
                allUndone = false;
            }
        }
        return allUndone;
    }

    /** Retry transient failures; give up immediately on business failures. */
    private static void retry(int attempts, Runnable op) {
        RuntimeException last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                op.run();
                return;
            } catch (InsufficientFundsException | InsufficientSharesException e) {
                throw e;
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw new IllegalStateException("gave up after " + attempts + " attempts", last);
    }
}
