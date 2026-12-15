package com.nextrade.portfolio;

import com.nextrade.common.event.TradeExecuted;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Portfolio state derived purely from trade events: nothing here is a mutable balance that
 * someone "updates". Replay the log and you get the same answer, which is what makes the state
 * recoverable and auditable.
 *
 * <p>Reports the <em>net change</em> from trades ({@code cashDelta}, {@code positionDelta}).
 * Opening balances belong to Account Service; current = opening + delta.
 *
 * <p>Feed it only trades that actually settled. Applying a trade that settlement rejected would
 * make this disagree with the accounts.
 *
 * <p>Idempotent by {@code tradeId} (a redelivered event changes nothing), and order-independent
 * (addition commutes), so replay order does not matter.
 */
public final class PortfolioProjection {

    private final Map<UUID, BigDecimal> cashDelta = new HashMap<>();
    private final Map<String, Integer> positionDelta = new HashMap<>();
    private final Set<UUID> applied = new HashSet<>();

    /** @return true if applied, false if this trade was already applied. */
    public synchronized boolean apply(TradeExecuted trade) {
        if (!applied.add(trade.tradeId())) {
            return false;
        }
        BigDecimal value = trade.executionPrice().multiply(BigDecimal.valueOf(trade.quantityFilled()));
        cashDelta.merge(trade.buyerAccountId(), value.negate(), BigDecimal::add);
        cashDelta.merge(trade.sellerAccountId(), value, BigDecimal::add);
        positionDelta.merge(key(trade.buyerAccountId(), trade.symbol()), trade.quantityFilled(), Integer::sum);
        positionDelta.merge(key(trade.sellerAccountId(), trade.symbol()), -trade.quantityFilled(), Integer::sum);
        return true;
    }

    /** Rebuild state from scratch by replaying an event log. */
    public static PortfolioProjection replay(Iterable<TradeExecuted> events) {
        PortfolioProjection projection = new PortfolioProjection();
        events.forEach(projection::apply);
        return projection;
    }

    public synchronized BigDecimal cashDelta(UUID account) {
        return cashDelta.getOrDefault(account, BigDecimal.ZERO);
    }

    public synchronized int positionDelta(UUID account, String symbol) {
        return positionDelta.getOrDefault(key(account, symbol), 0);
    }

    public synchronized int appliedCount() {
        return applied.size();
    }

    private static String key(UUID account, String symbol) {
        return account + "|" + symbol;
    }
}
