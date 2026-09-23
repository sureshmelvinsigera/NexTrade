package com.nextrade.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderPlaced(
        UUID orderId,
        UUID accountId,
        String symbol,
        OrderSide side,
        OrderType type,
        BigDecimal price,
        int quantity,
        String idempotencyKey,
        Instant placedAt
) {
    
}