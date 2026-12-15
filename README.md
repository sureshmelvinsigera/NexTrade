# NexTrade 📈

> A distributed, event-driven stock trading platform: Spring Boot microservices, an in-memory matching engine, and a Kafka-driven order lifecycle — designed to run on AWS EKS, and built around the hard parts of a real exchange rather than CRUD with a stock-ticker skin.

**The systems problem this demonstrates:** every fintech "trading app" tutorial stops at placing an order into a database. Real exchanges don't work that way — orders sit in a price-time-priority book, get matched concurrently against other orders for the *same* symbol, execute exactly once even under retries, and settle into two accounts atomically-enough that nobody's balance goes negative. NexTrade is a working answer to *"how would you actually build the thing behind the button?"* — built and documented the way a systems-design interview expects you to defend it.

The "customer" here is a synthetic retail brokerage, but the hard parts — matching, concurrency, idempotency, settlement — are the real ones.

## Project status

Honest snapshot, so you know what you are looking at. This is a work in progress: the core correctness logic is built and tested; the service wiring and cloud deployment are not.

| Area | Status | Evidence |
|---|---|---|
| Order book + matching (price-time priority, partial fills, market/limit, cancel) | Built, tested | `matching-engine/.../book`, `MatchingServiceTest`, load eval |
| Settlement saga (compensation, idempotent retries, duplicate protection) | Built, tested | `settlement-service/.../saga`, `SettlementSagaTest`, load eval |
| Event-sourced portfolio projection (replay, idempotent) | Built, tested | `portfolio-service/.../PortfolioProjection`, `PortfolioProjectionTest`, load eval |
| Concurrent load + invariant eval with fault injection | Built | `evals/` (see [Evaluation](#evaluation)) |
| Local infra (Postgres, Redis, Kafka, Jaeger, Prometheus, Grafana) | Written, not yet exercised | `docker-compose.yml` |
| Kafka wiring between services, REST APIs, persistence | **Not built** | Spring skeletons only |
| Account, Order, Market Data, Notification services; Gateway; Config Server | **Not built** | Spring skeletons only |
| Observability dashboards, CI/CD, Terraform, AWS deployment | **Not built** | Planned (roadmap) |

The core logic is deliberately plain Java with no framework, so the rules can be tested and attacked on their own before any infrastructure is involved. Spring and Kafka are the thin layer added on top.

## What it does (target design)

This is the intended behavior of the finished platform. See [Project status](#project-status) for what exists today.

- **Place and cancel orders** — market and limit orders, validated against a user's cash/holdings before they ever reach the book.
- **Match orders in real time** — a per-symbol order book (price-time priority) matches buy/sell orders as they arrive; partial fills are supported and re-queued correctly.
- **Stream live prices** — a market-data service pushes ticks over WebSockets, either from a simulated random-walk generator or a delayed free feed (Finnhub/Alpha Vantage), so the UI updates without polling.
- **Settle trades exactly once** — every order carries an idempotency key; a trade execution debits one portfolio and credits another through a saga, with compensating actions if settlement fails midway. No double-fills, no phantom shares.
- **Replay portfolio state from events** — trades are the source of truth. Portfolio holdings and cash balance are projections rebuilt by replaying the trade event log, not a mutable row that can silently drift.

## Architecture

Microservices, not a monolith — deliberately, because the point of this project is to get hands-on with the coordination problems a single process doesn't have: service-to-service failure, eventual consistency, and async settlement.

```mermaid
flowchart TD
    U["Client · WebSocket + REST"] --> GW["API Gateway<br/>Spring Cloud Gateway"]
    CFG[("Config Server<br/>Git-backed")] -.-> GW
    CFG -.-> ACC
    CFG -.-> ORD
    CFG -.-> ME
    CFG -.-> SET
    GW --> ACC["Account Service<br/>cash · holdings"]
    GW --> ORD["Order Service<br/>validate · idempotency key"]
    ORD -- "OrderPlaced" --> K[("Kafka / MSK")]
    K --> ME["Matching Engine<br/>per-symbol order book"]
    ME -- "TradeExecuted" --> K
    K --> SET["Settlement Service<br/>saga: debit ↔ credit"]
    SET -. "Resilience4j circuit breaker" .-> ACC
    K --> PORT["Portfolio Service<br/>event-sourced projection"]
    K --> NOTIF["Notification Service<br/>fills · alerts"]
    MD["Market Data Service<br/>live/simulated ticks"] -- "WebSocket" --> U
    ALL["all services"] -. "/actuator/prometheus" .-> PROM[("Prometheus")]
    PROM --> GRAF["Grafana<br/>dashboards"]
    ALL -. "OpenTelemetry spans<br/>(propagated through Kafka headers)" .-> JAEGER["Jaeger<br/>distributed traces"]
    E["Eval harness<br/>load test · consistency checks"] -.-> ME
```

Kubernetes-native load balancing throughout — every service is a K8s `Service` behind kube-proxy on EKS, so there's no client-side load balancer to build or explain separately; the platform already solves it, which is itself a deliberate choice worth defending ("why add Spring Cloud LoadBalancer when the cluster gives you this for free?").

## Project structure

Multi-module Maven build — a parent POM ([`pom.xml`](pom.xml)) pins shared dependency versions (Spring Boot 4.1.0, Spring Cloud 2025.0.0, Testcontainers, OpenTelemetry BOMs) so every service stays in lockstep, while each module still builds and deploys as its own independent JAR/Docker image. `common` holds the shared Kafka event contracts and DTOs both producers and consumers depend on.

```
nextrade/
├── pom.xml                    ← parent POM (packaging: pom)
├── common/                    ← shared DTOs, Kafka event schemas, exceptions
│   └── pom.xml
├── api-gateway/                ← Spring Cloud Gateway, auth/routing
│   └── pom.xml
├── config-server/               ← Spring Cloud Config, Git-backed
│   └── pom.xml
├── account-service/             ← cash balance, holdings
│   └── pom.xml
├── order-service/                ← order validation, idempotency keys
│   └── pom.xml
├── matching-engine/              ← per-symbol order book, price-time priority
│   └── pom.xml
├── settlement-service/           ← saga orchestration, compensating transactions
│   └── pom.xml
├── portfolio-service/            ← event-sourced projections
│   └── pom.xml
├── market-data-service/          ← live/simulated price ticks, WebSockets
│   └── pom.xml
├── notification-service/         ← async fill/alert notifications
│   └── pom.xml
├── evals/                        ← load test + invariant-checking harness
├── infra/
│   ├── prometheus/               ← scrape config for local dev
│   └── terraform/                ← VPC, EKS, MSK, RDS (planned)
├── docker-compose.yml             ← local infra: Postgres, Kafka, Redis, Jaeger, Prometheus, Grafana
├── DECISIONS.md
└── README.md
```

Each service module follows the same internal shape (standard Spring Boot layout):

```
order-service/
├── pom.xml
├── Dockerfile
└── src/
    ├── main/
    │   ├── java/com/nextrade/order/
    │   │   ├── OrderServiceApplication.java
    │   │   ├── controller/
    │   │   ├── service/
    │   │   ├── repository/
    │   │   ├── domain/
    │   │   ├── event/          ← Kafka producers/consumers
    │   │   └── config/
    │   └── resources/
    │       └── application.yml
    └── test/
        └── java/com/nextrade/order/
            ├── unit/
            └── integration/    ← Testcontainers
```

| Component | Responsibility |
|---|---|
| **API Gateway** | Single entry point, routing, auth token validation, rate limiting. |
| **Config Server** | Spring Cloud Config, Git-backed; every service pulls config at startup instead of bundling `application.yml` — change a rate limit or feature flag without a redeploy. |
| **Account Service** | Owns cash balance and holdings; exposes the only writes settlement is allowed to make. |
| **Order Service** | Accepts buy/sell requests, rejects orders the account can't cover, stamps an idempotency key, emits `OrderPlaced`. |
| **Matching Engine** | In-memory price-time-priority order book per symbol; consumes `OrderPlaced`, emits `TradeExecuted` on a match. The core systems-design piece — single-threaded per symbol to avoid lock contention. |
| **Settlement Service** | Orchestrates the saga that turns a trade into two account mutations; compensates (reverses) on partial failure instead of leaving accounts inconsistent. Calls to Account Service go through a Resilience4j circuit breaker so a slow/down Account Service fails fast instead of cascading. |
| **Portfolio Service** | Event-sourced: holdings and P&L are derived by replaying `TradeExecuted` events, not stored as a mutable balance. |
| **Market Data Service** | Publishes live or simulated price ticks over WebSockets; independent of the trading path so a market-data outage never blocks order flow. |
| **Notification Service** | Async consumer of trade/fill events; fan-out to email/SMS simulation. |
| **Metrics & dashboards** | Micrometer in every service exposes `/actuator/prometheus`; Prometheus scrapes it; Grafana dashboards surface order throughput, matching latency, circuit breaker state, and Kafka consumer lag — the system is observable, not just running. |
| **Distributed tracing** | OpenTelemetry instruments every service; the trace context is propagated through Kafka message headers (not just HTTP), so a single order's journey — Gateway → Order Service → Kafka → Matching Engine → Kafka → Settlement → Account Service → Kafka → Notification — shows up as one continuous trace in Jaeger, even though it crosses two async hops. |
| **Eval harness** | Load-tests order submission and asserts invariants after the fact: no account goes negative, no trade is double-settled, portfolio projections match the event log. Quality is measured, not assumed. |

## Tech stack (target)

Core logic and tests use plain Java 21. The rest is the planned stack; see [Project status](#project-status).

- **Java 21, Spring Boot 4.1.0** (Maven), **Spring Cloud 2025.0.0** (Gateway, Config Server, Resilience4j integration via `cloud-resilience4j`)
- **Kafka (AWS MSK)** — the backbone between order placement, matching, settlement, and notification
- **PostgreSQL (RDS)** — Account/Order services; **DynamoDB** — high-write trade log for the Matching Engine
- **Redis (ElastiCache)** — hot balance/holdings cache in front of Account Service
- **OAuth2 / JWT via AWS Cognito** — auth at the gateway
- **Spring Cloud Config** — Git-backed centralized configuration for every service
- **Kubernetes Service + kube-proxy (EKS-native)** — load balancing; no client-side balancer
- **Docker → ECR → EKS (Fargate or managed nodes)** — containerized deploy
- **Terraform** — infra as code for VPC, EKS, MSK, RDS
- **GitHub Actions** — build/test/push/deploy pipeline
- **Micrometer + Prometheus + Grafana** — metrics and dashboards
- **OpenTelemetry + Jaeger** — distributed tracing, with context propagated through Kafka headers so traces survive async hops

## Getting started

Prereqs: JDK 21+. Docker only for the local infra file.

Run the correctness eval (compiles the real sources with `javac`, no Maven or Docker needed):

```bash
git clone git@github.com:sureshmelvinsigera/NexTrade.git
cd NexTrade
evals/run.sh            # default seed 42, 20,000 orders
evals/run.sh 7 50000    # your own seed and order count
```

Build and test the modules with Maven (needs access to Maven Central):

```bash
mvn test -pl common,matching-engine,settlement-service,portfolio-service
```

Local infrastructure (Postgres, Redis, Kafka, Jaeger, Prometheus, Grafana):

```bash
cp .env.example .env    # set your own passwords
docker compose up -d
```

**Planned, not built yet:** running the services together and placing an order over REST.
The target interaction looks like this:

```bash
curl -s localhost:8080/api/v1/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 3f9c1e2a-..." \
  -d '{"symbol": "AAPL", "side": "BUY", "type": "LIMIT", "price": 190.00, "quantity": 10}'
```

**Never point this at real brokerage credentials or real money.** It is a learning platform; any market-data integration uses free delayed-data APIs only.

## Evaluation

`evals/run.sh` runs `ConcurrentLoadEval`. Four producer threads fire orders (about 5% delivered twice) at per-symbol single-threaded matchers, mirroring Kafka partitioned by symbol. Every trade is then settled **twice, concurrently**, through a gateway that randomly fails 5% of calls: half lose the request, half apply the change and lose the response. Then it checks, from the outside, what must hold however the threads interleaved:

- no order is filled for more than its quantity; no trade id is emitted twice
- every trade executes at the resting order's price (price-time priority)
- every trade reaches exactly one outcome; its duplicate delivery is ignored
- no trade is left stuck, and the compensation path is actually exercised
- cash and shares are conserved exactly; no balance goes negative
- the event-sourced projection equals the ledger exactly, even when replayed shuffled and with every event duplicated

A typical run (seed 42): 16,672 trades, 15,418 settled, 1,254 rejected and compensated, 0 stuck, all invariants held.

**The eval itself was tested.** I broke the production code on purpose (dropping idempotency, skipping compensation, removing duplicate protection, executing at the wrong price, a non-idempotent projection, not undoing a failed step) and confirmed each break fails the eval or a unit test. The first version missed two of those breaks; the eval was strengthened until it caught them. One break (a late duplicate of an already-undone operation) cannot occur in a synchronous test, so a deterministic unit test covers it instead.

What it does not prove: behavior across real networks and databases, process restarts, or true multi-node Kafka. Those need the integration phases.

## Roadmap

Each phase ships something runnable. The matching engine and the settlement saga are **core phases, not stretch** — this project is done when it survives concurrent load correctly, not when it compiles.

- [x] **Phase 0 — Foundations** (done: Maven multi-module build, `common` events, docker-compose; pending: Order Service hello-order): multi-module Maven build, docker-compose (Postgres, Kafka, Redis), first end-to-end "hello order" through Order Service only
- [ ] **Phase 1 — Account Service**: holdings/cash model, REST API, Testcontainers integration tests
- [ ] **Phase 2 — Order Service**: order validation, idempotency keys, `OrderPlaced` events onto Kafka
- [ ] **Phase 3 — Matching Engine** (in progress: order book + matching service done and tested; Kafka consumer/producer wiring pending): per-symbol order book, price-time priority, partial fills, `TradeExecuted` events
- [ ] **Phase 4 — Settlement saga** (in progress: saga, compensation and idempotency built and tested against an in-memory ledger; calling the real Account Service pending): orchestrated debit/credit across Account Service, compensating transactions on failure
- [ ] **Phase 5 — Portfolio Service** (in progress: projection and replay built and tested; Kafka consumer and persistence pending): event-sourced projections, replay-from-log recovery
- [ ] **Phase 6 — Market Data + WebSockets**: pluggable `MarketDataProvider` (live Finnhub feed with Resilience4j fallback to simulated random-walk), independent of the trading path
- [ ] **Phase 7 — Platform layer**: Spring Cloud Gateway, Config Server (Git-backed), Cognito JWT, Kubernetes-native load balancing, Resilience4j circuit breakers on all service-to-service calls
- [ ] **Phase 8 — Observability**: Micrometer on every service, Prometheus scraping, Grafana dashboards (throughput, matching latency, circuit breaker state, consumer lag); OpenTelemetry + Jaeger with trace context propagated through Kafka headers so a single order's journey is one continuous trace across every async hop
- [ ] **Phase 9 — Evals** (in progress: concurrent load + invariant eval with fault injection built; chaos test against real services pending): concurrent load test + invariant harness (no negative balances, no double-settlement), chaos test the settlement saga (kill mid-transaction, confirm compensation fires)
- [ ] **Phase 10 — AWS deployment**: Terraform for VPC/EKS/MSK/RDS, CI/CD via GitHub Actions, deployed demo
- [ ] **Phase 11 — Write-up**: design doc covering the matching-engine and saga decisions, written as if defending them in an interview
- [ ] **Stretch**: cancel/replace orders, stop-limit orders, multi-instance matching engine sharded by symbol

## Design decisions

Recorded in `DECISIONS.md` as they're made: why the matching engine is single-threaded per symbol · why settlement is a saga instead of a distributed transaction · why idempotency keys live on the order, not the trade · why portfolio state is event-sourced instead of a mutable balance · why market data is decoupled from the trading path · why DynamoDB for the trade log but Postgres for accounts.

## License

MIT