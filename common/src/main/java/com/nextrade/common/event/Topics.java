package com.nextrade.common.event;

/**
 * Kafka topic names, shared so producer and consumer can never disagree on a string.
 *
 * <p>Order, match and settlement topics are keyed by SYMBOL. Kafka sends every record with the
 * same key to the same partition, so all orders for one symbol arrive in order at one consumer
 * thread. That is what lets the matching engine stay lock-free (see DECISIONS.md).
 */
public final class Topics {

    /** Order Service -> Matching Engine. Key: symbol. Value: {@link OrderPlaced} JSON. */
    public static final String ORDERS_PLACED = "orders.placed";

    /** Matching Engine -> Settlement, Order Service. Key: symbol. Value: {@link TradeExecuted} JSON. */
    public static final String TRADES_EXECUTED = "trades.executed";

    /** Settlement -> Portfolio, Notification. Key: symbol. Value: {@link TradeExecuted} JSON of a settled trade. */
    public static final String TRADES_SETTLED = "trades.settled";

    /** Settlement -> Notification. Key: symbol. Value: {@link TradeExecuted} JSON of a trade that could not settle. */
    public static final String TRADES_REJECTED = "trades.rejected";

    private Topics() {
    }
}
