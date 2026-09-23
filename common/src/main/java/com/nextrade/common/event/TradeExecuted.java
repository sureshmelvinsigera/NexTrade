package com.nextrade.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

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