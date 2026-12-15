package com.nextrade.settlement.saga;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * What settlement needs from the account side. In production this is Account Service over
 * HTTP/Kafka behind a Resilience4j circuit breaker; in tests and evals it is {@link InMemoryLedger}.
 *
 * <p><b>Contract every implementation must honor:</b>
 * <ul>
 *   <li><b>Idempotent by {@code opId}.</b> Applying the same opId twice has the same effect as
 *       once. This is what makes retries safe when a response is lost.</li>
 *   <li><b>{@link #undo} is safe on an op that never applied.</b> It records the opId as
 *       cancelled, so a late-arriving duplicate of the original op is ignored. This matters
 *       because after a timeout the caller cannot know whether the op ran.</li>
 *   <li>Debits throw {@link InsufficientFundsException} / {@link InsufficientSharesException}
 *       rather than going negative.</li>
 * </ul>
 */
public interface AccountGateway {

    void debitCash(UUID account, BigDecimal amount, String opId);

    void creditCash(UUID account, BigDecimal amount, String opId);

    void debitShares(UUID account, String symbol, int quantity, String opId);

    void creditShares(UUID account, String symbol, int quantity, String opId);

    /** Reverse a previously issued DEBIT. Credits are never undone (see {@link SettlementSaga}). */
    void undo(String opId);
}
