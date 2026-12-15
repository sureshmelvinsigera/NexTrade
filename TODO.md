# To do

Remaining work for NexTrade, by phase. Status: 🟡 partly done, ⬜ not started.

| Phase | Remaining work | Status |
|-------|----------------|--------|
| 0 · Foundations | Run and verify docker-compose; Order Service hello-order | 🟡 |
| 1 · Account Service | Cash and holdings model, REST API, Postgres persistence, Testcontainers integration tests | ⬜ |
| 2 · Order Service | Validation, idempotency keys, `OrderPlaced` events onto Kafka | ⬜ |
| 3 · Matching Engine | Run the Kafka consumer and producer against a real broker | 🟡 |
| 4 · Settlement saga | Call the real Account Service instead of the in-memory ledger | 🟡 |
| 5 · Portfolio Service | Kafka consumer and persistence | 🟡 |
| 6 · Market Data + WebSockets | Pluggable `MarketDataProvider`: live Finnhub feed with Resilience4j fallback to a simulated random walk | ⬜ |
| 7 · Platform layer | Spring Cloud Gateway, Config Server, Cognito JWT, Kubernetes-native load balancing, circuit breakers | ⬜ |
| 8 · Observability | Done for the matching engine (metrics, traces, dashboard). Remaining: instrument the other services, add chaos and consumer-lag panels | 🟡 |
| 9 · Evals | Chaos test against real services (kill mid-saga, confirm compensation) | 🟡 |
| 10 · AWS deployment | Terraform for VPC, EKS, MSK and RDS; GitHub Actions CI/CD; deployed demo | ⬜ |
| 11 · Write-up | Design doc defending the matching-engine and saga decisions | ⬜ |
| Stretch | Cancel/replace and stop-limit orders; matching engine sharded by symbol | ⬜ |
