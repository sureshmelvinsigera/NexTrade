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
| Observability dashboards, CI/CD, Terraform, AWS deployment | **Not built** | Planned (see TODO.md) |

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

Multi-module Maven build — a parent POM ([`pom.xml`](pom.xml)) pins shared dependency versions (Spring Boot 4.1.0, Spring Cloud 2025.1.3, Testcontainers, OpenTelemetry BOMs) so every service stays in lockstep, while each module still builds and deploys as its own independent JAR/Docker image. `common` holds the shared Kafka event contracts and DTOs both producers and consumers depend on.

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

- **Java 21, Spring Boot 4.1.0** (Maven), **Spring Cloud 2025.1.3** (Gateway, Config Server, Resilience4j integration via `cloud-resilience4j`)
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

Prereqs: JDK 21+, Maven 3.9+, Docker Desktop. The eval needs only a JDK.

### 1. Run the correctness eval (no Maven or Docker)

Compiles the real sources with `javac` and runs 20,000 concurrent orders with injected faults:

```bash
git clone git@github.com:sureshmelvinsigera/NexTrade.git
cd NexTrade
evals/run.sh            # default seed 42, 20,000 orders
evals/run.sh 7 50000    # your own seed and order count
```

### 2. Build and test the modules

```bash
mvn test -pl common,matching-engine,settlement-service,portfolio-service
```

### 3. Start local infrastructure

Postgres, Redis, Kafka, Jaeger, Prometheus and Grafana:

```bash
cp .env.example .env    # then set your own passwords
docker compose up -d
docker compose ps
```

| Tool | URL |
|------|-----|
| Prometheus | http://localhost:9090 |
| Grafana (user `admin`, password from `.env`) | http://localhost:3001 |
| Jaeger | http://localhost:16686 |

Prometheus targets for the services show as down until those services run and expose metrics.

### 4. Try the matching engine on real Kafka

Install the shared module, then start the engine (port 8083):

```bash
mvn -pl common -am install -DskipTests
mvn -pl matching-engine spring-boot:run
```

In a second terminal, from the repo root, send a sell and a matching buy:

```bash
docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic orders.placed \
  --property parse.key=true --property key.separator='|' <<'EOF'
AAPL|{"orderId":"11111111-1111-1111-1111-111111111111","accountId":"22222222-2222-2222-2222-222222222222","symbol":"AAPL","side":"SELL","type":"LIMIT","price":"150.00","quantity":"10","idempotencyKey":"k1","placedAt":"2026-12-15T18:00:00Z"}
AAPL|{"orderId":"33333333-3333-3333-3333-333333333333","accountId":"44444444-4444-4444-4444-444444444444","symbol":"AAPL","side":"BUY","type":"LIMIT","price":"150.00","quantity":"10","idempotencyKey":"k2","placedAt":"2026-12-15T18:00:01Z"}
EOF

docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic trades.executed \
  --from-beginning --timeout-ms 5000
```

You should see one trade: 10 AAPL at 150.00 between the two accounts.

Shut down with `docker compose down` (add `-v` to also wipe the database volume).

## Observability

The matching engine is instrumented end to end. These screenshots come from a local run: five matching sell/buy pairs sent through Kafka (10 orders, 5 trades).

**Metrics.** Prometheus scrapes the engine's `/actuator/prometheus` endpoint and the counters track the orders consumed from `orders.placed`.

![Prometheus orders counter](docs/images/prometheus-orders-counter.png)

**Dashboard.** Grafana loads its data sources and the "NexTrade - Matching Engine" dashboard from files in `infra/grafana/`, so it works straight after `docker compose up`. Four of the stat tiles read 0 for "Service up" because only the matching engine was running.

![Grafana dashboard](docs/images/grafana-dashboard.png)

**Traces.** Every consumed order is traced with OpenTelemetry and exported to Jaeger. A trace covers the Kafka consume and the Kafka send of the resulting trade.

![Jaeger traces](docs/images/jaeger-trace-list.png)

![One order trace](docs/images/jaeger-trace-detail.png)

Only the matching engine is instrumented so far. Tracing across the other services is on the [TODO](TODO.md) list.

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

## What's built

| Area | What exists | Verified by |
|------|-------------|-------------|
| Matching engine | Per-symbol order book, price-time priority, partial fills, `TradeExecuted` events, redelivery protection | Unit tests; concurrent load eval |
| Settlement saga | Orchestrated debit and credit, compensating transactions, idempotent and retry-safe steps | Unit tests; concurrent load eval with fault injection |
| Portfolio projection | Event-sourced, idempotent, replayable from the event log | Unit tests; matches the ledger exactly in the eval |
| Shared events | `OrderPlaced` and `TradeExecuted` events, topic names, JSON codec | Unit tests |
| Evaluation harness | 20,000 concurrent orders with injected faults and 9 invariants checked; the harness itself was mutation-tested | `evals/run.sh` |
| Observability (matching engine) | Prometheus metrics, OpenTelemetry traces to Jaeger with Kafka spans, auto-provisioned Grafana dashboard | Run locally; screenshots below |
| Local infrastructure | docker-compose for Postgres, Redis, Kafka, Jaeger, Prometheus, Grafana | Config files only; not yet run |

The Kafka listener for the matching engine has been run against a local Kafka broker: a matching buy and sell order produced the expected trade. The other services are not yet wired to Kafka. See [TODO.md](TODO.md) for everything still to do.

## Design decisions

Recorded in `DECISIONS.md` as they're made: why the matching engine is single-threaded per symbol · why settlement is a saga instead of a distributed transaction · why idempotency keys live on the order, not the trade · why portfolio state is event-sourced instead of a mutable balance · why market data is decoupled from the trading path · why DynamoDB for the trade log but Postgres for accounts.

## License

MIT