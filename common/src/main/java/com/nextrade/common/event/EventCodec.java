package com.nextrade.common.event;

import com.nextrade.common.json.FlatJson;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * JSON encoding for the events that cross Kafka. Money is written as a JSON string
 * (e.g. "190.25"), never a number, so no consumer can round it through a double.
 *
 * <p>Readers ignore unknown fields, so a producer can add a field without breaking old consumers.
 * A missing required field is an error: a bad message must fail loudly, not become a null.
 */
public final class EventCodec {

    private EventCodec() {
    }

    public static String toJson(OrderPlaced e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orderId", e.orderId().toString());
        m.put("accountId", e.accountId().toString());
        m.put("symbol", e.symbol());
        m.put("side", e.side().name());
        m.put("type", e.type().name());
        m.put("price", e.price() == null ? null : e.price().toPlainString());
        m.put("quantity", e.quantity());
        m.put("idempotencyKey", e.idempotencyKey());
        m.put("placedAt", e.placedAt().toString());
        return FlatJson.write(m);
    }

    public static OrderPlaced orderPlacedFromJson(String json) {
        Map<String, String> m = FlatJson.parse(json);
        String price = m.get("price");
        return new OrderPlaced(
                UUID.fromString(required(m, "orderId")),
                UUID.fromString(required(m, "accountId")),
                required(m, "symbol"),
                OrderSide.valueOf(required(m, "side")),
                OrderType.valueOf(required(m, "type")),
                price == null ? null : new BigDecimal(price),
                Integer.parseInt(required(m, "quantity")),
                required(m, "idempotencyKey"),
                Instant.parse(required(m, "placedAt")));
    }

    public static String toJson(TradeExecuted e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tradeId", e.tradeId().toString());
        m.put("buyOrderId", e.buyOrderId().toString());
        m.put("sellOrderId", e.sellOrderId().toString());
        m.put("buyerAccountId", e.buyerAccountId().toString());
        m.put("sellerAccountId", e.sellerAccountId().toString());
        m.put("symbol", e.symbol());
        m.put("executionPrice", e.executionPrice().toPlainString());
        m.put("quantityFilled", e.quantityFilled());
        m.put("remainingQuantity", e.remainingQuantity());
        m.put("executedAt", e.executedAt().toString());
        return FlatJson.write(m);
    }

    public static TradeExecuted tradeExecutedFromJson(String json) {
        Map<String, String> m = FlatJson.parse(json);
        return new TradeExecuted(
                UUID.fromString(required(m, "tradeId")),
                UUID.fromString(required(m, "buyOrderId")),
                UUID.fromString(required(m, "sellOrderId")),
                UUID.fromString(required(m, "buyerAccountId")),
                UUID.fromString(required(m, "sellerAccountId")),
                required(m, "symbol"),
                new BigDecimal(required(m, "executionPrice")),
                Integer.parseInt(required(m, "quantityFilled")),
                Integer.parseInt(required(m, "remainingQuantity")),
                Instant.parse(required(m, "executedAt")));
    }

    private static String required(Map<String, String> m, String field) {
        String v = m.get(field);
        if (v == null) {
            throw new IllegalArgumentException("missing required field: " + field);
        }
        return v;
    }
}
