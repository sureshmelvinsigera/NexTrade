# NexTrade 📈

> A distributed, event-driven stock trading platform: Spring Boot microservices, an in-memory matching engine, and a Kafka-driven order lifecycle — deployed on AWS EKS like a real exchange, not a CRUD demo wearing a stock-ticker skin.

**The systems problem this demonstrates:** every fintech "trading app" tutorial stops at placing an order into a database. Real exchanges don't work that way — orders sit in a price-time-priority book, get matched concurrently against other orders for the *same* symbol, execute exactly once even under retries, and settle into two accounts atomically-enough that nobody's balance goes negative. NexTrade is a working answer to *"how would you actually build the thing behind the button?"* — built and documented the way a systems-design interview expects you to defend it.

The "customer" here is a synthetic retail brokerage, but the hard parts — matching, concurrency, idempotency, settlement — are the real ones.

## What it does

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
│   └── terraform/                ← VPC, EKS, MSK, RDS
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

## Tech stack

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

Prereqs: Java 21, Docker, Docker Compose.

```bash
git clone git@github.com:<you>/nextrade.git
cd nextrade
cp .env.example .env
docker compose up -d        # Postgres, Kafka, Redis — local infra
./mvnw spring-boot:run -pl order-service
./mvnw spring-boot:run -pl matching-engine
./mvnw spring-boot:run -pl settlement-service
# ...remaining services
```

Place an order against the running stack:

```bash
curl -s localhost:8080/api/v1/orders \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 3f9c1e2a-..." \
  -d '{"symbol": "AAPL", "side": "BUY", "type": "LIMIT", "price": 190.00, "quantity": 10}'
```

Watch it queue, match against the book, settle, and land in your portfolio — trace it end-to-end through the logs or Grafana once tracing is wired up.

The repo ships with a **seed script** for a handful of synthetic accounts and starting balances, so the matching engine has both sides of a trade to work with immediately.

**Never point this at real brokerage credentials or real money.** It's a learning platform; the market-data integration, if enabled, uses free delayed-data APIs only.

## Evaluation

`evals/` will hold a load-test + invariant-checking harness: fire concurrent orders at a single symbol, then assert no account went negative, no trade settled twice, and the portfolio projection matches the replayed event log exactly. This is the piece that actually proves the idempotency/saga story instead of just asserting it in a design doc.

## Roadmap

Each phase ships something runnable. The matching engine and the settlement saga are **core phases, not stretch** — this project is done when it survives concurrent load correctly, not when it compiles.

- [x] **Phase 0 — Foundations** (done: Maven multi-module build, `common` events, docker-compose; pending: Order Service hello-order): multi-module Maven build, docker-compose (Postgres, Kafka, Redis), first end-to-end "hello order" through Order Service only
- [ ] **Phase 1 — Account Service**: holdings/cash model, REST API, Testcontainers integration tests
- [ ] **Phase 2 — Order Service**: order validation, idempotency keys, `OrderPlaced` events onto Kafka
- [ ] **Phase 3 — Matching Engine** (in progress: order book + matching service done and tested; Kafka consumer/producer wiring pending): per-symbol order book, price-time priority, partial fills, `TradeExecuted` events
- [ ] **Phase 4 — Settlement saga**: orchestrated debit/credit across Account Service, compensating transactions on failure
- [ ] **Phase 5 — Portfolio Service**: event-sourced projections, replay-from-log recovery
- [ ] **Phase 6 — Market Data + WebSockets**: pluggable `MarketDataProvider` (live Finnhub feed with Resilience4j fallback to simulated random-walk), independent of the trading path
- [ ] **Phase 7 — Platform layer**: Spring Cloud Gateway, Config Server (Git-backed), Cognito JWT, Kubernetes-native load balancing, Resilience4j circuit breakers on all service-to-service calls
- [ ] **Phase 8 — Observability**: Micrometer on every service, Prometheus scraping, Grafana dashboards (throughput, matching latency, circuit breaker state, consumer lag); OpenTelemetry + Jaeger with trace context propagated through Kafka headers so a single order's journey is one continuous trace across every async hop
- [ ] **Phase 9 — Evals**: concurrent load test + invariant harness (no negative balances, no double-settlement), chaos test the settlement saga (kill mid-transaction, confirm compensation fires)
- [ ] **Phase 10 — AWS deployment**: Terraform for VPC/EKS/MSK/RDS, CI/CD via GitHub Actions, deployed demo
- [ ] **Phase 11 — Write-up**: design doc covering the matching-engine and saga decisions, written as if defending them in an interview
- [ ] **Stretch**: cancel/replace orders, stop-limit orders, multi-instance matching engine sharded by symbol

## Design decisions

Recorded in `DECISIONS.md` as they're made: why the matching engine is single-threaded per symbol · why settlement is a saga instead of a distributed transaction · why idempotency keys live on the order, not the trade · why portfolio state is event-sourced instead of a mutable balance · why market data is decoupled from the trading path · why DynamoDB for the trade log but Postgres for accounts.

## License

MIT