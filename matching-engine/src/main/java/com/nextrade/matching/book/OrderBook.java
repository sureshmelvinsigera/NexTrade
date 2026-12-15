package com.nextrade.matching.book;

import com.nextrade.common.event.OrderSide;
import com.nextrade.common.event.OrderType;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Order book for ONE symbol, with price-time priority.
 *
 * <ul>
 *   <li>Best price first: highest bid, lowest ask.</li>
 *   <li>At the same price, first in is first filled (FIFO queue per price level).</li>
 *   <li>A trade executes at the <em>resting</em> order's price, so an aggressive order can
 *       get a better price than it asked for, never a worse one.</li>
 * </ul>
 *
 * <p><b>Not thread-safe by design.</b> Correctness comes from one thread owning each symbol
 * (in production: Kafka partitioned by symbol, one consumer per partition). Adding locks here
 * would be slower and harder to reason about. See DECISIONS.md.
 *
 * <p>Known simplifications: no self-trade prevention, no stop orders, no time-in-force.
 */
public final class OrderBook {

    private final String symbol;
    // Bids: highest price first. Asks: lowest price first.
    private final TreeMap<BigDecimal, ArrayDeque<BookOrder>> bids =
            new TreeMap<>(Collections.reverseOrder());
    private final TreeMap<BigDecimal, ArrayDeque<BookOrder>> asks = new TreeMap<>();
    private final Map<UUID, BookOrder> resting = new HashMap<>();

    public OrderBook(String symbol) {
        this.symbol = symbol;
    }

    public String symbol() {
        return symbol;
    }

    /** Match the incoming order against the book; any unfilled LIMIT remainder rests. */
    public List<Fill> submit(BookOrder incoming) {
        List<Fill> fills = new ArrayList<>();
        TreeMap<BigDecimal, ArrayDeque<BookOrder>> opposite =
                incoming.side() == OrderSide.BUY ? asks : bids;

        while (incoming.remaining() > 0 && !opposite.isEmpty()) {
            Map.Entry<BigDecimal, ArrayDeque<BookOrder>> level = opposite.firstEntry();
            if (!crosses(incoming, level.getKey())) {
                break;
            }
            ArrayDeque<BookOrder> queue = level.getValue();
            while (incoming.remaining() > 0 && !queue.isEmpty()) {
                BookOrder maker = queue.peekFirst();
                int qty = Math.min(incoming.remaining(), maker.remaining());
                incoming.reduce(qty);
                maker.reduce(qty);
                fills.add(toFill(incoming, maker, level.getKey(), qty));
                if (maker.remaining() == 0) {
                    queue.pollFirst();
                    resting.remove(maker.orderId());
                }
            }
            if (queue.isEmpty()) {
                opposite.remove(level.getKey());
            }
        }

        // Only LIMIT orders rest. A MARKET remainder is dropped: there is no price to rest at.
        if (incoming.remaining() > 0 && incoming.type() == OrderType.LIMIT) {
            rest(incoming);
        }
        return fills;
    }

    /** Remove a resting order. Returns false if it is not resting (filled, cancelled, unknown). */
    public boolean cancel(UUID orderId) {
        BookOrder order = resting.remove(orderId);
        if (order == null) {
            return false;
        }
        TreeMap<BigDecimal, ArrayDeque<BookOrder>> side =
                order.side() == OrderSide.BUY ? bids : asks;
        ArrayDeque<BookOrder> queue = side.get(order.price());
        if (queue != null) {
            for (Iterator<BookOrder> it = queue.iterator(); it.hasNext(); ) {
                if (it.next().orderId().equals(orderId)) {
                    it.remove();
                    break;
                }
            }
            if (queue.isEmpty()) {
                side.remove(order.price());
            }
        }
        return true;
    }

    public BigDecimal bestBid() {
        return bids.isEmpty() ? null : bids.firstKey();
    }

    public BigDecimal bestAsk() {
        return asks.isEmpty() ? null : asks.firstKey();
    }

    public int restingOrderCount() {
        return resting.size();
    }

    private boolean crosses(BookOrder incoming, BigDecimal restingPrice) {
        if (incoming.type() == OrderType.MARKET) {
            return true;
        }
        return incoming.side() == OrderSide.BUY
                ? incoming.price().compareTo(restingPrice) >= 0
                : incoming.price().compareTo(restingPrice) <= 0;
    }

    private void rest(BookOrder order) {
        TreeMap<BigDecimal, ArrayDeque<BookOrder>> side =
                order.side() == OrderSide.BUY ? bids : asks;
        side.computeIfAbsent(order.price(), p -> new ArrayDeque<>()).addLast(order);
        resting.put(order.orderId(), order);
    }

    private Fill toFill(BookOrder incoming, BookOrder maker, BigDecimal price, int qty) {
        boolean incomingBuys = incoming.side() == OrderSide.BUY;
        BookOrder buyer = incomingBuys ? incoming : maker;
        BookOrder seller = incomingBuys ? maker : incoming;
        return new Fill(buyer.orderId(), seller.orderId(), buyer.accountId(),
                seller.accountId(), price, qty, incoming.remaining());
    }
}
