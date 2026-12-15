package com.nextrade.matching;

import com.nextrade.common.event.OrderPlaced;
import com.nextrade.common.event.TradeExecuted;
import com.nextrade.matching.book.BookOrder;
import com.nextrade.matching.book.Fill;
import com.nextrade.matching.book.OrderBook;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns {@link OrderPlaced} events into {@link TradeExecuted} events.
 *
 * <p>Plain Java on purpose (no Spring, no Kafka) so the matching rules are testable on their
 * own. The Kafka listener that calls {@link #onOrderPlaced} is a thin layer added later.
 *
 * <p>Threading contract: every call for a given symbol must come from the same thread. Kafka
 * partitioning by symbol gives that for free.
 *
 * <p>Idempotency: a redelivered {@code OrderPlaced} (Kafka is at-least-once) is ignored, so the
 * same order can never match twice. This set is in memory only. A restart loses it, so a real
 * deployment must rebuild it from the order log. Called out in DECISIONS.md as a known gap.
 */
public class MatchingService {

    private final Map<String, OrderBook> books = new HashMap<>();
    private final Set<UUID> seenOrders = new HashSet<>();
    private final Clock clock;

    public MatchingService() {
        this(Clock.systemUTC());
    }

    public MatchingService(Clock clock) {
        this.clock = clock;
    }

    public List<TradeExecuted> onOrderPlaced(OrderPlaced event) {
        if (!seenOrders.add(event.orderId())) {
            return List.of(); // duplicate delivery
        }
        OrderBook book = books.computeIfAbsent(event.symbol(), OrderBook::new);
        BookOrder order = new BookOrder(event.orderId(), event.accountId(), event.side(),
                event.type(), event.price(), event.quantity());

        Instant now = clock.instant();
        return book.submit(order).stream()
                .map(f -> toEvent(event.symbol(), f, now))
                .toList();
    }

    public boolean cancel(String symbol, UUID orderId) {
        OrderBook book = books.get(symbol);
        return book != null && book.cancel(orderId);
    }

    public OrderBook bookFor(String symbol) {
        return books.get(symbol);
    }

    private TradeExecuted toEvent(String symbol, Fill f, Instant now) {
        return new TradeExecuted(UUID.randomUUID(), f.buyOrderId(), f.sellOrderId(),
                f.buyerAccountId(), f.sellerAccountId(), symbol, f.price(), f.quantity(),
                f.aggressorRemaining(), now);
    }
}
