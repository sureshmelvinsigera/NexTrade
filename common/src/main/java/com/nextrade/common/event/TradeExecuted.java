package com.nextrade.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A single fill: one match between a buy order and a sell order.
 *
 * <p>One order can produce several of these (partial fills). Each carries its own
 * {@code tradeId}, so downstream consumers can deduplicate per fill.
 *
 * <p>{@code remainingQuantity} is what is left on the <em>incoming</em> (aggressor) order
 * after this fill. Zero means the aggressor is fully filled.
 */
public record TradeExecuted(
        UUID tradeId,
        UUID buyOrderId,
        UUID sellOrderId,
        UUID buyerAccountId,
        UUID sellerAccountId,
        String symbol,
        BigDecimal executionPrice,
        int quantityFilled,
        int remainingQuantity,
        Instant executedAt
) {
}
