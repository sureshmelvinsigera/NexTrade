package com.nextrade.evals;

import com.nextrade.common.event.OrderPlaced;
import com.nextrade.common.event.OrderSide;
import com.nextrade.common.event.OrderType;
import com.nextrade.common.event.TradeExecuted;
import com.nextrade.matching.MatchingService;
import com.nextrade.portfolio.PortfolioProjection;
import com.nextrade.settlement.saga.AccountGateway;
import com.nextrade.settlement.saga.InMemoryLedger;
import com.nextrade.settlement.saga.SettlementResult;
import com.nextrade.settlement.saga.SettlementSaga;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Concurrent load + invariant check for matching, settlement and the portfolio projection.
 *
 * <p>What it does: many producer threads fire orders at per-symbol single-threaded matchers
 * (mirroring Kafka partitioned by symbol), with some orders delivered twice. Every resulting
 * trade is then settled TWICE, concurrently, through a gateway that randomly fails: sometimes
 * before applying, sometimes after applying but before acknowledging (a lost ack).
 *
 * <p>Then it asserts, from the outside, what must be true no matter how threads interleaved:
 * no overfilled order, every trade settled at most once, no money or shares created or destroyed,
 * no negative balances, and the event-sourced projection agreeing with the ledger exactly.
 *
 * <p>Interleavings differ every run; the invariants must hold on every one. Exit code 1 on any
 * violation. Run: {@code evals/run.sh [seed] [orders]}.
 */
public final class ConcurrentLoadEval {

    private static final String[] SYMBOLS = {"AAPL", "MSFT", "TSLA"};
    private static final int ACCOUNTS = 40;
    private static final BigDecimal START_CASH = new BigDecimal("150000.00");
    private static final int START_SHARES = 150;
    private static final double FAULT_RATE = 0.05;

    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 42L;
        int orderCount = args.length > 1 ? Integer.parseInt(args[1]) : 20_000;
        System.out.printf("seed=%d orders=%d accounts=%d symbols=%d fault-rate=%.0f%%%n",
                seed, orderCount, ACCOUNTS, SYMBOLS.length, FAULT_RATE * 100);

        // ---- world setup -------------------------------------------------------------
        List<UUID> accounts = new ArrayList<>();
        InMemoryLedger ledger = new InMemoryLedger();
        for (int i = 0; i < ACCOUNTS; i++) {
            UUID a = UUID.randomUUID();
            accounts.add(a);
            ledger.fund(a, START_CASH);
            for (String s : SYMBOLS) {
                ledger.seedShares(a, s, START_SHARES);
            }
        }
        BigDecimal initialCash = ledger.totalCash();
        Map<String, Long> initialShares = new HashMap<>();
        Map<UUID, BigDecimal> openingCash = new HashMap<>();
        Map<String, Integer> openingShares = new HashMap<>();
        for (UUID a : accounts) {
            openingCash.put(a, ledger.cash(a));
            for (String s : SYMBOLS) {
                openingShares.put(a + "|" + s, ledger.shares(a, s));
            }
        }
        for (String s : SYMBOLS) {
            initialShares.put(s, ledger.totalShares(s));
        }

        // ---- 1. matching under concurrent load ---------------------------------------
        Random rnd = new Random(seed);
        List<OrderPlaced> orders = new ArrayList<>();
        for (int i = 0; i < orderCount; i++) {
            boolean buy = rnd.nextBoolean();
            boolean market = rnd.nextInt(10) == 0;
            BigDecimal price = market ? null
                    : BigDecimal.valueOf(9500 + rnd.nextInt(100), 2); // 95.00 .. 95.99
            orders.add(new OrderPlaced(UUID.randomUUID(), accounts.get(rnd.nextInt(ACCOUNTS)),
                    SYMBOLS[rnd.nextInt(SYMBOLS.length)], buy ? OrderSide.BUY : OrderSide.SELL,
                    market ? OrderType.MARKET : OrderType.LIMIT, price, 1 + rnd.nextInt(50),
                    "k" + i, Instant.now()));
        }

        Map<String, MatchingService> matchers = new HashMap<>();
        Map<String, ExecutorService> partitions = new HashMap<>();
        for (String s : SYMBOLS) {
            matchers.put(s, new MatchingService());
            partitions.put(s, Executors.newSingleThreadExecutor()); // one thread per symbol
        }
        ConcurrentLinkedQueue<TradeExecuted> trades = new ConcurrentLinkedQueue<>();
        // Arrival order per order, assigned inside the symbol's single thread. Used to tell the
        // resting order (arrived first) from the aggressor when checking the price rule.
        Map<UUID, Long> arrival = new java.util.concurrent.ConcurrentHashMap<>();
        Map<String, Long> arrivalCounters = new java.util.concurrent.ConcurrentHashMap<>();

        ExecutorService producers = Executors.newFixedThreadPool(4);
        long t0 = System.nanoTime();
        for (int p = 0; p < 4; p++) {
            final int slice = p;
            producers.submit(() -> {
                ThreadLocalRandom r = ThreadLocalRandom.current();
                for (int i = slice; i < orders.size(); i += 4) {
                    OrderPlaced o = orders.get(i);
                    int deliveries = r.nextInt(20) == 0 ? 2 : 1; // ~5% redelivered
                    for (int d = 0; d < deliveries; d++) {
                        partitions.get(o.symbol()).submit(() -> {
                            arrival.computeIfAbsent(o.orderId(),
                                    id -> arrivalCounters.merge(o.symbol(), 1L, Long::sum));
                            trades.addAll(matchers.get(o.symbol()).onOrderPlaced(o));
                        });
                    }
                }
            });
        }
        producers.shutdown();
        producers.awaitTermination(2, TimeUnit.MINUTES);
        for (ExecutorService e : partitions.values()) {
            e.shutdown();
            e.awaitTermination(2, TimeUnit.MINUTES);
        }
        double matchMs = (System.nanoTime() - t0) / 1e6;

        // ---- invariant: matching ------------------------------------------------------
        Map<UUID, Integer> filled = new HashMap<>();
        Map<UUID, OrderPlaced> byId = new HashMap<>();
        orders.forEach(o -> byId.put(o.orderId(), o));
        Map<UUID, Integer> tradeIdCounts = new HashMap<>();
        for (TradeExecuted t : trades) {
            filled.merge(t.buyOrderId(), t.quantityFilled(), Integer::sum);
            filled.merge(t.sellOrderId(), t.quantityFilled(), Integer::sum);
            tradeIdCounts.merge(t.tradeId(), 1, Integer::sum);
        }
        for (Map.Entry<UUID, Integer> e : filled.entrySet()) {
            int qty = byId.get(e.getKey()).quantity();
            check(e.getValue() <= qty, "order " + e.getKey() + " overfilled: " + e.getValue() + " > " + qty);
        }
        check(tradeIdCounts.values().stream().allMatch(c -> c == 1), "duplicate tradeId emitted");
        for (TradeExecuted t : trades) {
            OrderPlaced buy = byId.get(t.buyOrderId());
            OrderPlaced sell = byId.get(t.sellOrderId());
            // The resting order is whichever arrived first. Trades must execute at ITS limit
            // price (price-time priority), so the aggressor never overpays or undersells.
            OrderPlaced resting = arrival.get(buy.orderId()) < arrival.get(sell.orderId()) ? buy : sell;
            check(resting.type() == OrderType.LIMIT && t.executionPrice().compareTo(resting.price()) == 0,
                    "trade " + t.tradeId() + " did not execute at the resting order's price");
            boolean buyOk = buy.type() == OrderType.MARKET || t.executionPrice().compareTo(buy.price()) <= 0;
            boolean sellOk = sell.type() == OrderType.MARKET || t.executionPrice().compareTo(sell.price()) >= 0;
            check(buyOk && sellOk, "trade " + t.tradeId() + " outside a participant's limit price");
        }
        System.out.printf("matching:   %d trades from %d orders (+~5%% redeliveries) in %.0f ms%n",
                trades.size(), orders.size(), matchMs);

        // ---- 2. settlement under duplicates, concurrency and faults -------------------
        AccountGateway flaky = new FlakyGateway(ledger, FAULT_RATE);
        SettlementSaga saga = new SettlementSaga(flaky);

        List<TradeExecuted> workList = new ArrayList<>(trades);
        workList.addAll(new ArrayList<>(trades)); // every trade delivered twice
        Collections.shuffle(workList, new Random(seed + 1));

        ConcurrentLinkedQueue<TradeExecuted> settled = new ConcurrentLinkedQueue<>();
        Map<SettlementResult, Integer> outcome = new EnumMap<>(SettlementResult.class);
        ExecutorService settlers = Executors.newFixedThreadPool(8);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        long t1 = System.nanoTime();
        for (TradeExecuted t : workList) {
            futures.add(settlers.submit(() -> {
                SettlementResult r = saga.settle(t);
                synchronized (outcome) {
                    outcome.merge(r, 1, Integer::sum);
                }
                if (r == SettlementResult.SETTLED) {
                    settled.add(t);
                }
            }));
        }
        for (java.util.concurrent.Future<?> f : futures) {
            f.get();
        }
        settlers.shutdown();
        double settleMs = (System.nanoTime() - t1) / 1e6;

        int settledCount = outcome.getOrDefault(SettlementResult.SETTLED, 0);
        int rejected = outcome.getOrDefault(SettlementResult.REJECTED_COMPENSATED, 0);
        int stuck = outcome.getOrDefault(SettlementResult.STUCK, 0);
        int duplicates = outcome.getOrDefault(SettlementResult.DUPLICATE, 0);
        System.out.printf("settlement: %d settled, %d rejected+compensated, %d stuck, %d duplicates ignored in %.0f ms%n",
                settledCount, rejected, stuck, duplicates, settleMs);

        // ---- invariants: settlement + ledger ------------------------------------------
        check(settledCount + rejected + stuck == trades.size(),
                "each trade must reach exactly one terminal outcome");
        check(duplicates == trades.size(), "each trade's second delivery must be ignored as DUPLICATE");
        check(rejected > 0, "eval did not exercise the compensation path (0 rejections); loosen balances");
        check(stuck == 0, stuck + " trades STUCK (money/shares possibly in limbo)");
        check(ledger.totalCash().compareTo(initialCash) == 0,
                "cash not conserved: " + ledger.totalCash() + " vs " + initialCash);
        for (String s : SYMBOLS) {
            check(ledger.totalShares(s) == initialShares.get(s), "shares of " + s + " not conserved");
        }
        for (UUID a : accounts) {
            check(ledger.cash(a).signum() >= 0, "negative cash for " + a);
            for (String s : SYMBOLS) {
                check(ledger.shares(a, s) >= 0, "negative shares for " + a + " " + s);
            }
        }

        // ---- invariant: event-sourced projection equals the ledger --------------------
        PortfolioProjection live = new PortfolioProjection();
        settled.forEach(live::apply);
        List<TradeExecuted> shuffledLog = new ArrayList<>(settled);
        Collections.shuffle(shuffledLog, new Random(seed + 2));
        shuffledLog.addAll(new ArrayList<>(settled)); // replay with every event duplicated
        PortfolioProjection replayed = PortfolioProjection.replay(shuffledLog);
        check(live.appliedCount() == settledCount, "projection applied count != settled count");
        for (UUID a : accounts) {
            check(ledger.cash(a).subtract(openingCash.get(a)).compareTo(live.cashDelta(a)) == 0,
                    "projection cash disagrees with ledger for " + a);
            check(live.cashDelta(a).compareTo(replayed.cashDelta(a)) == 0,
                    "shuffled+duplicated replay changed cash for " + a);
            for (String s : SYMBOLS) {
                int ledgerDelta = ledger.shares(a, s) - openingShares.get(a + "|" + s);
                check(ledgerDelta == live.positionDelta(a, s),
                        "projection shares disagree with ledger for " + a + " " + s);
                check(live.positionDelta(a, s) == replayed.positionDelta(a, s),
                        "shuffled+duplicated replay changed shares for " + a + " " + s);
            }
        }

        // ---- verdict ------------------------------------------------------------------
        if (failures.isEmpty()) {
            System.out.println("RESULT: PASS - all invariants held");
        } else {
            System.out.println("RESULT: FAIL - " + failures.size() + " violation(s):");
            failures.stream().limit(10).forEach(f -> System.out.println("  - " + f));
            System.exit(1);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failures.add(message);
        }
    }

    /**
     * Wraps a gateway and randomly fails calls: half before applying (request lost) and half
     * after applying (response lost). The second kind is the dangerous one, and exactly what
     * idempotent opIds exist to survive.
     */
    private static final class FlakyGateway implements AccountGateway {
        private final AccountGateway delegate;
        private final double rate;

        FlakyGateway(AccountGateway delegate, double rate) {
            this.delegate = delegate;
            this.rate = rate;
        }

        private void run(Runnable op) {
            double roll = ThreadLocalRandom.current().nextDouble();
            if (roll < rate / 2) {
                throw new IllegalStateException("injected: request lost");
            }
            op.run();
            if (roll > 1 - rate / 2) {
                throw new IllegalStateException("injected: response lost after apply");
            }
        }

        @Override
        public void debitCash(UUID account, BigDecimal amount, String opId) {
            run(() -> delegate.debitCash(account, amount, opId));
        }

        @Override
        public void creditCash(UUID account, BigDecimal amount, String opId) {
            run(() -> delegate.creditCash(account, amount, opId));
        }

        @Override
        public void debitShares(UUID account, String symbol, int quantity, String opId) {
            run(() -> delegate.debitShares(account, symbol, quantity, opId));
        }

        @Override
        public void creditShares(UUID account, String symbol, int quantity, String opId) {
            run(() -> delegate.creditShares(account, symbol, quantity, opId));
        }

        @Override
        public void undo(String opId) {
            run(() -> delegate.undo(opId));
        }
    }
}
