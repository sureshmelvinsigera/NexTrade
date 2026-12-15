package com.nextrade.portfolio;

import com.nextrade.common.event.TradeExecuted;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortfolioProjectionTest {

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    private TradeExecuted trade(UUID buyer, UUID seller, String price, int qty) {
        return new TradeExecuted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                buyer, seller, "AAPL", new BigDecimal(price), qty, 0, Instant.now());
    }

    @Test
    void buyerLosesCashAndGainsSharesSellerTheOpposite() {
        PortfolioProjection p = new PortfolioProjection();
        p.apply(trade(alice, bob, "100", 5));

        assertEquals(0, new BigDecimal("-500").compareTo(p.cashDelta(alice)));
        assertEquals(5, p.positionDelta(alice, "AAPL"));
        assertEquals(0, new BigDecimal("500").compareTo(p.cashDelta(bob)));
        assertEquals(-5, p.positionDelta(bob, "AAPL"));
    }

    @Test
    void redeliveredEventChangesNothing() {
        PortfolioProjection p = new PortfolioProjection();
        TradeExecuted t = trade(alice, bob, "100", 5);

        assertTrue(p.apply(t));
        assertFalse(p.apply(t));
        assertEquals(5, p.positionDelta(alice, "AAPL"));
    }

    @Test
    void replayInAnyOrderGivesTheSameState() {
        List<TradeExecuted> log = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            log.add(i % 2 == 0 ? trade(alice, bob, "99.5", i) : trade(bob, alice, "101.25", i));
        }
        PortfolioProjection inOrder = PortfolioProjection.replay(log);
        List<TradeExecuted> shuffled = new ArrayList<>(log);
        Collections.shuffle(shuffled);
        PortfolioProjection reordered = PortfolioProjection.replay(shuffled);

        assertEquals(0, inOrder.cashDelta(alice).compareTo(reordered.cashDelta(alice)));
        assertEquals(inOrder.positionDelta(alice, "AAPL"), reordered.positionDelta(alice, "AAPL"));
    }

    @Test
    void everyTradeMovesCashAndSharesBetweenTwoPartiesSoTotalsStayZero() {
        PortfolioProjection p = PortfolioProjection.replay(List.of(
                trade(alice, bob, "100", 7), trade(bob, alice, "98", 3)));

        assertEquals(0, p.cashDelta(alice).add(p.cashDelta(bob)).signum());
        assertEquals(0, p.positionDelta(alice, "AAPL") + p.positionDelta(bob, "AAPL"));
    }
}
