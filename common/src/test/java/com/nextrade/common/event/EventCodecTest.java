package com.nextrade.common.event;

import com.nextrade.common.json.FlatJson;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventCodecTest {

    private final Instant now = Instant.parse("2026-12-15T17:05:00.123456Z");

    @Test
    void orderPlacedSurvivesARoundTrip() {
        OrderPlaced original = new OrderPlaced(UUID.randomUUID(), UUID.randomUUID(), "AAPL",
                OrderSide.BUY, OrderType.LIMIT, new BigDecimal("190.250"), 10, "key-1", now);

        assertEquals(original, EventCodec.orderPlacedFromJson(EventCodec.toJson(original)));
    }

    @Test
    void marketOrderKeepsItsNullPrice() {
        OrderPlaced original = new OrderPlaced(UUID.randomUUID(), UUID.randomUUID(), "TSLA",
                OrderSide.SELL, OrderType.MARKET, null, 3, "key-2", now);

        OrderPlaced decoded = EventCodec.orderPlacedFromJson(EventCodec.toJson(original));

        assertNull(decoded.price());
        assertEquals(original, decoded);
    }

    @Test
    void moneyIsWrittenAsAStringSoItCannotBeRoundedThroughADouble() {
        OrderPlaced e = new OrderPlaced(UUID.randomUUID(), UUID.randomUUID(), "AAPL",
                OrderSide.BUY, OrderType.LIMIT, new BigDecimal("0.1"), 1, "k", now);

        assertTrue(EventCodec.toJson(e).contains("\"price\":\"0.1\""));
    }

    @Test
    void tradeExecutedSurvivesARoundTripIncludingScale() {
        TradeExecuted original = new TradeExecuted(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MSFT",
                new BigDecimal("411.0500"), 25, 5, now);

        TradeExecuted decoded = EventCodec.tradeExecutedFromJson(EventCodec.toJson(original));

        assertEquals(original, decoded); // record equality uses BigDecimal.equals, so scale matters
    }

    @Test
    void awkwardCharactersInStringsAreEscapedAndRestored() {
        OrderPlaced original = new OrderPlaced(UUID.randomUUID(), UUID.randomUUID(), "AAPL",
                OrderSide.BUY, OrderType.LIMIT, new BigDecimal("1"), 1,
                "he said \"hi\" \\ and\nnewline\ttab é", now);

        assertEquals(original, EventCodec.orderPlacedFromJson(EventCodec.toJson(original)));
    }

    @Test
    void unknownFieldsAreIgnoredSoProducersCanAddFields() {
        TradeExecuted original = new TradeExecuted(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "AAPL",
                new BigDecimal("1.5"), 2, 0, now);
        String json = EventCodec.toJson(original);
        String withExtra = json.substring(0, json.length() - 1) + ",\"venue\":\"X\"}";

        assertEquals(original, EventCodec.tradeExecutedFromJson(withExtra));
    }

    @Test
    void aMissingRequiredFieldFailsLoudly() {
        assertThrows(IllegalArgumentException.class,
                () -> EventCodec.tradeExecutedFromJson("{\"tradeId\":\"" + UUID.randomUUID() + "\"}"));
    }

    @Test
    void malformedJsonIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> FlatJson.parse("{\"a\":"));
        assertThrows(IllegalArgumentException.class, () -> FlatJson.parse("{\"a\":{\"b\":1}}"));
        assertThrows(IllegalArgumentException.class, () -> FlatJson.parse("{\"a\":1} extra"));
        assertThrows(IllegalArgumentException.class, () -> FlatJson.parse("not json"));
    }

    @Test
    void flatJsonParsesNumbersAndNullsAndEmptyObjects() {
        Map<String, String> m = FlatJson.parse(" { \"n\" : 42 , \"x\" : null , \"s\" : \"v\" } ");

        assertEquals("42", m.get("n"));
        assertNull(m.get("x"));
        assertTrue(m.containsKey("x"));
        assertEquals("v", m.get("s"));
        assertTrue(FlatJson.parse("{}").isEmpty());
    }
}
