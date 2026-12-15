package com.nextrade.settlement.saga;

import com.nextrade.common.event.TradeExecuted;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettlementSagaTest {

    private static final String SYMBOL = "AAPL";

    private final UUID buyer = UUID.randomUUID();
    private final UUID seller = UUID.randomUUID();
    private final InMemoryLedger ledger = new InMemoryLedger();

    private TradeExecuted trade(String price, int qty) {
        return new TradeExecuted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                buyer, seller, SYMBOL, new BigDecimal(price), qty, 0, Instant.now());
    }

    private void fundBuyer(String cash) {
        ledger.fund(buyer, new BigDecimal(cash));
    }

    private void giveSellerShares(int qty) {
        ledger.seedShares(seller, SYMBOL, qty);
    }

    @Test
    void happyPathMovesCashAndSharesBetweenAccounts() {
        fundBuyer("1000");
        giveSellerShares(10);

        SettlementResult result = new SettlementSaga(ledger).settle(trade("100", 5));

        assertEquals(SettlementResult.SETTLED, result);
        assertEquals(0, new BigDecimal("500").compareTo(ledger.cash(buyer)));
        assertEquals(0, new BigDecimal("500").compareTo(ledger.cash(seller)));
        assertEquals(5, ledger.shares(buyer, SYMBOL));
        assertEquals(5, ledger.shares(seller, SYMBOL));
    }

    @Test
    void buyerWithoutEnoughCashIsRejectedAndNothingChanges() {
        fundBuyer("100");
        giveSellerShares(10);

        SettlementResult result = new SettlementSaga(ledger).settle(trade("100", 5));

        assertEquals(SettlementResult.REJECTED_COMPENSATED, result);
        assertEquals(0, new BigDecimal("100").compareTo(ledger.cash(buyer)));
        assertEquals(10, ledger.shares(seller, SYMBOL));
    }

    @Test
    void sellerWithoutSharesIsRejectedAndBuyersCashIsReturned() {
        fundBuyer("1000");
        giveSellerShares(2); // trade needs 5

        SettlementResult result = new SettlementSaga(ledger).settle(trade("100", 5));

        assertEquals(SettlementResult.REJECTED_COMPENSATED, result);
        // The buyer's cash was debited in step 1, then must be given back.
        assertEquals(0, new BigDecimal("1000").compareTo(ledger.cash(buyer)));
        assertEquals(0, ledger.shares(buyer, SYMBOL));
        assertEquals(2, ledger.shares(seller, SYMBOL));
    }

    @Test
    void sameTradeDeliveredTwiceSettlesOnlyOnce() {
        fundBuyer("1000");
        giveSellerShares(10);
        SettlementSaga saga = new SettlementSaga(ledger);
        TradeExecuted t = trade("100", 5);

        assertEquals(SettlementResult.SETTLED, saga.settle(t));
        assertEquals(SettlementResult.DUPLICATE, saga.settle(t));
        assertEquals(0, new BigDecimal("500").compareTo(ledger.cash(buyer)));
    }

    @Test
    void lostAcknowledgementOnADebitDoesNotDoubleCharge() {
        fundBuyer("1000");
        giveSellerShares(10);
        // First call to debitCash applies the debit, then reports failure (response lost).
        AtomicInteger calls = new AtomicInteger();
        AccountGateway lossy = new DelegatingGateway(ledger) {
            @Override
            public void debitCash(UUID account, BigDecimal amount, String opId) {
                super.debitCash(account, amount, opId);
                if (calls.getAndIncrement() == 0) {
                    throw new IllegalStateException("response lost");
                }
            }
        };

        SettlementResult result = new SettlementSaga(lossy).settle(trade("100", 5));

        assertEquals(SettlementResult.SETTLED, result);
        assertEquals(0, new BigDecimal("500").compareTo(ledger.cash(buyer))); // charged once
    }

    @Test
    void transientFailuresOnCreditsAreRetriedUntilTheyLand() {
        fundBuyer("1000");
        giveSellerShares(10);
        AtomicInteger failures = new AtomicInteger(3);
        AccountGateway flaky = new DelegatingGateway(ledger) {
            @Override
            public void creditShares(UUID account, String symbol, int quantity, String opId) {
                if (failures.getAndDecrement() > 0) {
                    throw new IllegalStateException("timeout");
                }
                super.creditShares(account, symbol, quantity, opId);
            }
        };

        assertEquals(SettlementResult.SETTLED, new SettlementSaga(flaky).settle(trade("100", 5)));
        assertEquals(5, ledger.shares(buyer, SYMBOL));
    }

    @Test
    void creditsThatNeverSucceedReportStuckInsteadOfPretendingToSettle() {
        fundBuyer("1000");
        giveSellerShares(10);
        Predicate<String> always = op -> true;
        AccountGateway broken = new DelegatingGateway(ledger) {
            @Override
            public void creditCash(UUID account, BigDecimal amount, String opId) {
                if (always.test(opId)) {
                    throw new IllegalStateException("account service down");
                }
            }
        };

        assertEquals(SettlementResult.STUCK, new SettlementSaga(broken).settle(trade("100", 5)));
    }

    /** Forwards everything to a real ledger; tests override just the call they want to break. */
    private static class DelegatingGateway implements AccountGateway {
        private final AccountGateway delegate;

        DelegatingGateway(AccountGateway delegate) {
            this.delegate = delegate;
        }

        @Override
        public void debitCash(UUID account, BigDecimal amount, String opId) {
            delegate.debitCash(account, amount, opId);
        }

        @Override
        public void creditCash(UUID account, BigDecimal amount, String opId) {
            delegate.creditCash(account, amount, opId);
        }

        @Override
        public void debitShares(UUID account, String symbol, int quantity, String opId) {
            delegate.debitShares(account, symbol, quantity, opId);
        }

        @Override
        public void creditShares(UUID account, String symbol, int quantity, String opId) {
            delegate.creditShares(account, symbol, quantity, opId);
        }

        @Override
        public void undo(String opId) {
            delegate.undo(opId);
        }
    }

    @Test
    void ledgerIgnoresALateDuplicateOfAnOpThatWasUndoneBeforeItArrived() {
        fundBuyer("1000");

        ledger.undo("op-1");                                   // undo arrives first
        ledger.debitCash(buyer, new BigDecimal("400"), "op-1"); // delayed original arrives later

        assertTrue(new BigDecimal("1000").compareTo(ledger.cash(buyer)) == 0);
    }
}
