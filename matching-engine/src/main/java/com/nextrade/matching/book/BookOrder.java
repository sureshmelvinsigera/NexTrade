package com.nextrade.matching.book;

import com.nextrade.common.event.OrderSide;
import com.nextrade.common.event.OrderType;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * An order as the matching engine sees it. Mutable on purpose: {@code remaining} shrinks as
 * fills happen. Only ever touched by the single thread that owns its symbol's book.
 */
public final class BookOrder {

    private final UUID orderId;
    private final UUID accountId;
    private final OrderSide side;
    private final OrderType type;
    private final BigDecimal price; // null for MARKET orders
    private int remaining;

    public BookOrder(UUID orderId, UUID accountId, OrderSide side, OrderType type,
                     BigDecimal price, int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        if (type == OrderType.LIMIT && (price == null || price.signum() <= 0)) {
            throw new IllegalArgumentException("limit order needs a positive price");
        }
        this.orderId = orderId;
        this.accountId = accountId;
        this.side = side;
        this.type = type;
        this.price = price;
        this.remaining = quantity;
    }

    public UUID orderId() { return orderId; }
    public UUID accountId() { return accountId; }
    public OrderSide side() { return side; }
    public OrderType type() { return type; }
    public BigDecimal price() { return price; }
    public int remaining() { return remaining; }

    void reduce(int qty) {
        remaining -= qty;
    }
}
