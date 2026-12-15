# Design Decisions

Recorded as they are made. Each entry captures the decision, the alternatives considered, and why the alternatives lost — the reasoning is the point, not just the outcome.

---

## Why the matching engine is single-threaded per symbol

**Decision:** Each symbol's order book is processed sequentially by a single consumer, not concurrently across threads.

**Alternatives considered:**
- Lock the order book per operation, allow multiple threads to process the same symbol concurrently.
- Process all symbols on a shared thread pool with per-symbol locking.

**Why single-threaded per symbol won:** Price-time priority requires a strict, global ordering of operations against one book. Lock-based concurrency introduces contention exactly where correctness matters most, and gets harder to reason about under load, not easier. Kafka partitioning by symbol gives sequential delivery for free — all orders for AAPL land on the same partition, consumed by the same thread, in arrival order. This trades raw throughput on any single symbol for correctness that is simple to prove and simple to explain. Real exchanges take a similar approach for exactly this reason.

**Trade-off accepted:** Throughput for one symbol is capped by a single thread's speed. Scaling further means sharding differently (e.g. splitting extremely high-volume symbols), not adding locks.

---

## Why settlement is a saga instead of a distributed transaction

**Decision:** Settlement runs as an orchestrated saga (a sequence of local transactions with compensating actions) rather than a two-phase-commit-style distributed transaction across Account Service and Portfolio Service.

**Alternatives considered:**
- Two-phase commit (2PC) across service databases.
- A single shared database for both accounts and trades (collapsing the service boundary).

**Why the saga won:** 2PC requires a coordinator and locks resources across services for the duration of the transaction — this doesn't survive a service being briefly unavailable, and it reintroduces tight coupling between services that are supposed to be independently deployable. A saga accepts that failure mid-sequence is normal and designs for it explicitly: if the credit step fails after the debit succeeded, a compensating transaction reverses the debit. This is slower to reason about upfront but far more resilient in practice, and it's the pattern real distributed systems actually use for this kind of cross-service consistency.

**Trade-off accepted:** There is a window, however brief, where the system is in an intermediate state (debited but not yet credited). The system must tolerate and correctly resolve that window rather than pretending it doesn't exist.

---

## Why idempotency keys live on the order, not the trade

**Decision:** The idempotency key is attached when an order is submitted, not when a trade executes.

**Alternatives considered:**
- Generate an idempotency key at the point of trade execution.
- Deduplicate at the settlement step only.

**Why the order-level key won:** The failure mode this protects against happens at submission time — a client retries a request because of a timeout or dropped connection, and the same order must not be placed twice. By the time a trade executes, the order has already been accepted and deduplicated; keying at that later stage would miss the actual point of duplication. Keying at the order also makes the check cheap and early: reject the duplicate before it ever reaches the matching engine, rather than after.

**Trade-off accepted:** A single order that partially fills across multiple trades needs its child trades correctly attributed back to one idempotency key, which adds a small amount of bookkeeping in the Matching Engine and Settlement Service.

---

## Why portfolio state is event-sourced instead of a mutable balance

**Decision:** Portfolio holdings and cash position are derived by replaying `TradeExecuted` events, not stored as a single mutable row that gets updated in place.

**Alternatives considered:**
- A mutable `balance` column updated with each trade.
- Mutable balance plus a separate audit log for history.

**Why event sourcing won:** A mutable balance can silently drift — a missed update, a double-applied update, or a bug in an update path leaves no trace of what happened, only a wrong number with no way to reconstruct how it got wrong. Event sourcing makes the trade log the single source of truth; the current balance is just a projection that can always be rebuilt by replaying history. This also makes "what did my portfolio look like on Tuesday" a real, answerable query instead of something that needs a separate audit system bolted on.

**Trade-off accepted:** Reading current state requires replaying (or reading a maintained projection of) the event log rather than a single row read — this needs a snapshotting strategy once the log gets long, which is a deliberately deferred concern for later phases.

---

## Why market data is decoupled from the trading path

**Decision:** The Market Data Service publishes price ticks independently over WebSockets; it has no ability to block or slow down order placement, matching, or settlement.

**Alternatives considered:**
- Have Order Service query Market Data Service synchronously to validate limit order prices against the current market.
- Merge market data into the same service as the order book.

**Why decoupling won:** Market data is inherently less reliable than the trading path — it may depend on an external, rate-limited API (Finnhub) that can degrade or go down. If order placement depended on a live synchronous call to market data, an external outage would take down the ability to trade at all, which is the wrong failure mode: the trading path should degrade gracefully (stale or simulated prices) rather than fail outright. Resilience4j provides a circuit breaker with a fallback to a simulated random-walk feed specifically so market data issues never propagate into the trading path.

**Trade-off accepted:** Order Service does not synchronously validate limit prices against live market data at submission time; validation happens against the order book itself during matching, not against an external price feed.

---

## Why DynamoDB for the trade log but Postgres for accounts

**Decision:** The Matching Engine's trade log uses DynamoDB; Account Service and Order Service use PostgreSQL.

**Alternatives considered:**
- Postgres everywhere, for a single consistent data layer.
- DynamoDB everywhere, for a single consistent data layer.

**Why the split won:** These two data stores are solving different problems. The trade log is a high-write, append-only, ID-lookup-only workload — trades are written once, never updated, and read by ID or by symbol/time range. DynamoDB's throughput characteristics fit that shape well, and its schema-less design tolerates the trade log's fields evolving over time without migrations. Accounts and orders, in contrast, need relational integrity (foreign keys, transactional updates to cash and holdings together) and the query flexibility of SQL — a much better fit for Postgres. Using one database everywhere would mean compromising one of these two workloads to fit the other.

**Trade-off accepted:** Two different data stores means two different operational tools, two backup strategies, and no cross-store transactions — reinforcing why the trade log and account mutations are connected via the settlement saga rather than a shared database transaction.

---

## Why Kubernetes-native load balancing instead of Spring Cloud LoadBalancer

**Decision:** Load balancing between service instances relies on Kubernetes `Service` objects and kube-proxy rather than a client-side load balancer library.

**Alternatives considered:**
- Spring Cloud LoadBalancer, with each client maintaining its own view of available instances.
- A dedicated service mesh (Istio/Linkerd) for traffic management.

**Why Kubernetes-native won:** Since the platform already runs on EKS, the cluster provides load balancing for free at the infrastructure layer — adding a second, client-side load balancing library on top would duplicate what the platform already does correctly, and would need its own service-discovery mechanism to know which instances exist. A service mesh would add real capability (retries, mTLS, fine-grained traffic shaping) but is more operational complexity than this project's scope currently justifies.

**Trade-off accepted:** Less fine-grained client-side control over load balancing strategy (e.g. no per-client weighted routing) — acceptable because nothing in this system currently needs it. A service mesh remains a reasonable stretch goal if that changes.

---

## Why Spring Boot 4.1.0 and Spring Cloud 2025.1.3

**Decision:** The parent POM targets Spring Boot 4.1.0 and Spring Cloud 2025.1.3 rather than the 3.x line.

**Alternatives considered:**
- Spring Boot 3.3.x / Spring Cloud 2023.0.x, a more battle-tested, widely-documented combination.

**Why 4.1.0 won:** `cloud-gateway`, `cloud-config-server`, and `cloud-resilience4j` all require Spring Boot ≥4.0.0 in the Initializr metadata available at build time; staying on 3.x would have meant either dropping these starters or hand-rolling equivalents. Building on the current generation also means the skills and any gotchas encountered are current, not tied to a line that will be superseded sooner.

**Trade-off accepted:** Less mature ecosystem documentation and Stack Overflow coverage compared to the well-worn 3.x line — expect to lean on official reference docs more than community answers when something doesn't behave as expected.

---

## Why trades execute at the resting order's price

**Decision:** When an incoming order crosses the book, the trade price is the price of the order already resting, not the incoming order's limit.

**Alternatives considered:** Execute at the incoming order's limit price; execute at the midpoint.

**Why resting price won:** It is the standard price-time-priority rule. The order that was in the book first set the price others could trade against. A buyer willing to pay 105 who meets a seller asking 100 pays 100, and the seller never receives less than asked. Executing at the aggressor's limit would let the aggressor overpay, and would make the displayed book prices untrustworthy.

**Trade-off accepted:** `executionPrice` can differ from the buy order's limit price, so downstream services (Settlement) must charge the execution price, never the original limit.

---

## Known gaps in the matching engine (deliberate, tracked)

- **Duplicate-order memory is in-process only.** `MatchingService` ignores a redelivered `OrderPlaced` using an in-memory set. A restart forgets it, so a real deployment must rebuild the set (or the whole book) by replaying the order log before consuming. Until then, idempotency holds within one process lifetime only.
- **No self-trade prevention.** An account can match its own resting order.
- **MARKET orders never rest.** Any unfilled market quantity is dropped, not queued.
- **Single-threaded per symbol is a contract, not enforced.** `OrderBook` has no locks. The caller must guarantee one thread per symbol (Kafka partitioning by symbol key).

---

## Why settlement debits first, credits last, and never undoes a credit

**Decision:** The settlement saga debits the buyer's cash and the seller's shares first (compensatable), then credits the seller's cash and buyer's shares (retried forward, never reversed).

**Alternatives considered:**
- Credit first, debit last.
- Treat all four steps as compensatable and undo whatever completed on any failure.

**Why this order won:** Reversing a debit is giving something back, which cannot fail for lack of funds. Reversing a credit is taking something back, which can fail if the recipient already spent it, leaving money in limbo with no clean way out. So the steps that can fail for business reasons (no money, no shares) go first and are fully undoable, and the steps after the pivot cannot fail for business reasons and are simply retried until they land. Every operation carries an idempotency key, so a retry after a lost response never applies twice.

**A subtle rule that matters:** a failed step is recorded *before* it is issued, and compensation undoes it too. After a timeout the caller cannot know whether the operation ran, so `undo` must be safe on something that never applied, and must also block a delayed duplicate from applying afterwards. Removing that line from the saga makes the load eval fail on conserved cash.

**Trade-off accepted:** If credits keep failing, the trade is reported `STUCK` (money debited, not yet credited) rather than silently dropped. Production needs a durable retry queue and an operator alert for that state. It is a surfaced, visible condition, not a hidden inconsistency.

---

## Why the load eval injects faults instead of only testing the happy path

**Decision:** The concurrent eval settles every trade twice, concurrently, through a gateway that fails 5% of calls, half before applying and half after applying (lost response).

**Why:** The bugs that matter in settlement appear only under duplicates, retries and concurrency. A test that never fails the network cannot tell a correct saga from a broken one. The eval was itself checked by deliberately breaking the code and confirming it fails; its first version missed two such breaks, and was strengthened (tighter balances so compensation actually runs, and a resting-price check using arrival order).

**Trade-off accepted:** This exercises an in-memory ledger, not a real database or network, so it proves the saga logic, not the infrastructure.

