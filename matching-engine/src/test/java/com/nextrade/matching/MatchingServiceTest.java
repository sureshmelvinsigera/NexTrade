package com.nextrade.matching;

import com.nextrade.common.event.OrderPlaced;
import com.nextrade.common.event.OrderSide;
import com.nextrade.common.event.OrderType;
import com.nextrade.common.event.TradeExecuted;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MatchingServiceTest {

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();
    private final MatchingService service = new MatchingService();

    private OrderPlaced order(UUID id, UUID account, OrderSide side, OrderType type,
                              String price, int qty) {
        return new OrderPlaced(id, account, "AAPL", side, type,
                price == null ? null : new BigDecimal(price), qty, "key-" + id, Instant.now());
    }

    @Test
    void ordersThatDoNotCrossBothRest() {
        assertTrue(service.onOrderPlaced(
                order(UUID.randomUUID(), alice, OrderSide.SELL, OrderType.LIMIT, "101", 10)).isEmpty());
        assertTrue(service.onOrderPlaced(
                order(UUID.randomUUID(), bob, OrderSide.BUY, OrderType.LIMIT, "99", 10)).isEmpty());
        assertEquals(0, new BigDecimal("101").compareTo(service.bookFor("AAPL").bestAsk()));
        assertEquals(0, new BigDecimal("99").compareTo(service.bookFor("AAPL").bestBid()));
    }

    @Test
    void tradeExecutesAtRestingPriceNotAggressorLimit() {
        service.onOrderPlaced(order(UUID.randomUUID(), alice, OrderSide.SELL, OrderType.LIMIT, "100", 10));

        List<TradeExecuted> trades = service.onOrderPlaced(
                order(UUID.randomUUID(), bob, OrderSide.BUY, OrderType.LIMIT, "105", 10));

        assertEquals(1, trades.size());
        assertEquals(0, new BigDecimal("100").compareTo(trades.get(0).executionPrice()));
        assertEquals(0, trades.get(0).remainingQuantity());
        assertEquals(alice, trades.get(0).sellerAccountId());
        assertEquals(bob, trades.get(0).buyerAccountId());
    }

    @Test
    void bestPriceFillsFirstThenFifoWithinALevel() {
        UUID sell100First = UUID.randomUUID();
        UUID sell100Second = UUID.randomUUID();
        UUID sell99 = UUID.randomUUID();
        service.onOrderPlaced(order(sell100First, alice, OrderSide.SELL, OrderType.LIMIT, "100", 5));
        service.onOrderPlaced(order(sell100Second, carol, OrderSide.SELL, OrderType.LIMIT, "100", 5));
        service.onOrderPlaced(order(sell99, carol, OrderSide.SELL, OrderType.LIMIT, "99", 3));

        List<TradeExecuted> trades = service.onOrderPlaced(
                order(UUID.randomUUID(), bob, OrderSide.BUY, OrderType.LIMIT, "100", 12));

        assertEquals(3, trades.size());
        assertEquals(sell99, trades.get(0).sellOrderId());
        assertEquals(sell100First, trades.get(1).sellOrderId());
        assertEquals(sell100Second, trades.get(2).sellOrderId());
        assertEquals(4, trades.get(2).quantityFilled());
        assertEquals(9, trades.get(0).remainingQuantity());
        assertEquals(4, trades.get(1).remainingQuantity());
        assertEquals(0, trades.get(2).remainingQuantity());
    }

    @Test
    void unfilledLimitRemainderRestsInTheBook() {
        service.onOrderPlaced(order(UUID.randomUUID(), alice, OrderSide.SELL, OrderType.LIMIT, "100", 4));

        List<TradeExecuted> trades = service.onOrderPlaced(
                order(UUID.randomUUID(), bob, OrderSide.BUY, OrderType.LIMIT, "100", 10));

        assertEquals(1, trades.size());
        assertEquals(6, trades.get(0).remainingQuantity());
        assertEquals(0, new BigDecimal("100").compareTo(service.bookFor("AAPL").bestBid()));
    }

    @Test
    void marketOrderRemainderIsDroppedNotRested() {
        service.onOrderPlaced(order(UUID.randomUUID(), alice, OrderSide.SELL, OrderType.LIMIT, "100", 3));

        List<TradeExecuted> trades = service.onOrderPlaced(
                order(UUID.randomUUID(), bob, OrderSide.BUY, OrderType.MARKET, null, 10));

        assertEquals(3, trades.get(0).quantityFilled());
        assertNull(service.bookFor("AAPL").bestBid());
        assertEquals(0, service.bookFor("AAPL").restingOrderCount());
    }

    @Test
    void cancelledOrderCanNoLongerMatch() {
        UUID id = UUID.randomUUID();
        service.onOrderPlaced(order(id, alice, OrderSide.BUY, OrderType.LIMIT, "98", 5));

        assertTrue(service.cancel("AAPL", id));
        assertTrue(!service.cancel("AAPL", id));
        assertTrue(service.onOrderPlaced(
                order(UUID.randomUUID(), bob, OrderSide.SELL, OrderType.LIMIT, "98", 5)).isEmpty());
    }

    @Test
    void redeliveredOrderIsIgnoredSoItCannotFillTwice() {
        service.onOrderPlaced(order(UUID.randomUUID(), alice, OrderSide.SELL, OrderType.LIMIT, "100", 10));
        OrderPlaced buy = order(UUID.randomUUID(), bob, OrderSide.BUY, OrderType.LIMIT, "100", 10);

        assertEquals(1, service.onOrderPlaced(buy).size());
        assertTrue(service.onOrderPlaced(buy).isEmpty());
    }

    @Test
    void limitOrderWithoutPriceIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.onOrderPlaced(
                order(UUID.randomUUID(), bob, OrderSide.BUY, OrderType.LIMIT, null, 5)));
    }
}
