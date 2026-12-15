package com.nextrade.settlement.saga;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory {@link AccountGateway} for tests and evals. NOT for production: one big lock, no
 * persistence. It exists to honor the gateway contract exactly (idempotent opIds, safe undo) so
 * the saga can be tested for correctness under concurrency and injected failures.
 */
public final class InMemoryLedger implements AccountGateway {

    private final Map<UUID, BigDecimal> cash = new HashMap<>();
    private final Map<String, Integer> shares = new HashMap<>();
    /** opId -> how to reverse it; null for credits, which are never reversed. */
    private final Map<String, Runnable> applied = new HashMap<>();
    private final Set<String> cancelled = new HashSet<>();

    public synchronized void fund(UUID account, BigDecimal amount) {
        cash.merge(account, amount, BigDecimal::add);
    }

    public synchronized void seedShares(UUID account, String symbol, int quantity) {
        shares.merge(key(account, symbol), quantity, Integer::sum);
    }

    public synchronized BigDecimal cash(UUID account) {
        return cash.getOrDefault(account, BigDecimal.ZERO);
    }

    public synchronized int shares(UUID account, String symbol) {
        return shares.getOrDefault(key(account, symbol), 0);
    }

    public synchronized BigDecimal totalCash() {
        return cash.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public synchronized long totalShares(String symbol) {
        return shares.entrySet().stream()
                .filter(e -> e.getKey().endsWith("|" + symbol))
                .mapToLong(Map.Entry::getValue)
                .sum();
    }

    @Override
    public synchronized void debitCash(UUID account, BigDecimal amount, String opId) {
        if (alreadyHandled(opId)) {
            return;
        }
        if (cash(account).compareTo(amount) < 0) {
            throw new InsufficientFundsException(account + " cannot cover " + amount);
        }
        cash.merge(account, amount.negate(), BigDecimal::add);
        applied.put(opId, () -> cash.merge(account, amount, BigDecimal::add));
    }

    @Override
    public synchronized void creditCash(UUID account, BigDecimal amount, String opId) {
        if (alreadyHandled(opId)) {
            return;
        }
        cash.merge(account, amount, BigDecimal::add);
        applied.put(opId, null);
    }

    @Override
    public synchronized void debitShares(UUID account, String symbol, int quantity, String opId) {
        if (alreadyHandled(opId)) {
            return;
        }
        if (shares(account, symbol) < quantity) {
            throw new InsufficientSharesException(account + " lacks " + quantity + " " + symbol);
        }
        shares.merge(key(account, symbol), -quantity, Integer::sum);
        applied.put(opId, () -> shares.merge(key(account, symbol), quantity, Integer::sum));
    }

    @Override
    public synchronized void creditShares(UUID account, String symbol, int quantity, String opId) {
        if (alreadyHandled(opId)) {
            return;
        }
        shares.merge(key(account, symbol), quantity, Integer::sum);
        applied.put(opId, null);
    }

    @Override
    public synchronized void undo(String opId) {
        if (applied.containsKey(opId)) {
            Runnable inverse = applied.remove(opId);
            if (inverse == null) {
                throw new IllegalStateException("credits are never undone: " + opId);
            }
            inverse.run();
        }
        cancelled.add(opId); // also blocks a late duplicate of an op that never applied
    }

    private boolean alreadyHandled(String opId) {
        return applied.containsKey(opId) || cancelled.contains(opId);
    }

    private static String key(UUID account, String symbol) {
        return account + "|" + symbol;
    }
}
