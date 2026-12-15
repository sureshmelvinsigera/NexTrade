package com.nextrade.matching.book;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One match produced by the book. {@code aggressorRemaining} is what is left on the incoming
 * order after this fill.
 */
public record Fill(
        UUID buyOrderId,
        UUID sellOrderId,
        UUID buyerAccountId,
        UUID sellerAccountId,
        BigDecimal price,
        int quantity,
        int aggressorRemaining
) {
}
