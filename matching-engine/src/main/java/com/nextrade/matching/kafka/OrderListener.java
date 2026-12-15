package com.nextrade.matching.kafka;

import com.nextrade.common.event.EventCodec;
import com.nextrade.common.event.OrderPlaced;
import com.nextrade.common.event.Topics;
import com.nextrade.common.event.TradeExecuted;
import com.nextrade.matching.MatchingService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Thin Kafka adapter: decode, match, publish. All matching rules live in
 * {@link MatchingService}, which is tested without Spring or Kafka.
 *
 * <p>Orders arrive keyed by symbol, so one thread handles a given symbol in order. Trades are
 * published with the same key, which keeps each symbol's trades ordered for Settlement too.
 */
@Component
public class OrderListener {

    private static final Logger log = LoggerFactory.getLogger(OrderListener.class);

    private final MatchingService matching;
    private final KafkaTemplate<String, String> kafka;
    private final Counter ordersConsumed;
    private final Counter tradesPublished;

    public OrderListener(MatchingService matching, KafkaTemplate<String, String> kafka,
                         MeterRegistry registry) {
        this.matching = matching;
        this.kafka = kafka;
        this.ordersConsumed = Counter.builder("nextrade.orders.consumed")
                .description("Orders read from orders.placed").register(registry);
        this.tradesPublished = Counter.builder("nextrade.trades.published")
                .description("Trades written to trades.executed").register(registry);
    }

    @KafkaListener(topics = Topics.ORDERS_PLACED, groupId = "matching-engine")
    public void onOrderPlaced(String json) {
        OrderPlaced order = EventCodec.orderPlacedFromJson(json);
        ordersConsumed.increment();
        List<TradeExecuted> trades = matching.onOrderPlaced(order);
        for (TradeExecuted trade : trades) {
            kafka.send(Topics.TRADES_EXECUTED, trade.symbol(), EventCodec.toJson(trade));
            tradesPublished.increment();
        }
        log.info("order {} {} {} x{} -> {} trade(s)", order.orderId(), order.side(),
                order.symbol(), order.quantity(), trades.size());
    }
}
