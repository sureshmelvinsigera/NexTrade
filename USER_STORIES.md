# User Stories

Every story below is written from the trader's (user's) perspective and mapped to the service(s) that implement it and the roadmap phase it belongs to. Use this table to check that no service is being built without a real user-facing reason, and that every story has a home.

Format: **As a** trader, **I want** ..., **so that** ...

| # | User Story | Primary Service(s) | Supporting Service(s) | Roadmap Phase | Status |
|---|---|---|---|---|---|
| 1 | As a trader, I want to sign up and log in securely, so that my account and holdings are protected. | API Gateway | Account Service | Phase 7 (Platform layer; Cognito JWT) | Not started |
| 2 | As a trader, I want to see my starting cash balance when I open an account, so that I know what I have available to trade. | Account Service | n/a | Phase 1 | Not started |
| 3 | As a trader, I want to see live or near-live prices for a stock, so that I can decide when to buy or sell. | Market Data Service | n/a | Phase 6 | Not started |
| 4 | As a trader, I want to place a market order, so that I can buy or sell immediately at the best available price. | Order Service | Matching Engine | Phase 2, Phase 3 | Not started |
| 5 | As a trader, I want to place a limit order, so that I only buy or sell at a price I choose. | Order Service | Matching Engine | Phase 2, Phase 3 | Not started |
| 6 | As a trader, I want my order rejected immediately if I don't have enough cash or shares, so that I don't submit an order I can't afford. | Order Service | Account Service | Phase 2 | Not started |
| 7 | As a trader, I want my order to never be placed twice if my app retries the request, so that I'm not accidentally double-charged or double-filled. | Order Service | n/a | Phase 2 | Not started |
| 8 | As a trader, I want to see my order's status change (Pending → Open/Filled), so that I know what's happening with my trade. | Order Service | Matching Engine | Phase 3 | Not started |
| 9 | As a trader, I want a limit order that isn't immediately matched to wait in the order book, so that it fills automatically when the market reaches my price. | Matching Engine | n/a | Phase 3 | In progress: order book logic done and tested; Kafka wiring pending |
| 10 | As a trader, I want a large order to be able to fill in multiple partial pieces, so that I still get filled even if no single counter-order covers my full quantity. | Matching Engine | n/a | Phase 3 | In progress: order book logic done and tested; Kafka wiring pending |
| 11 | As a trader, I want my trade to settle exactly once, so that I'm never double-charged or double-credited for the same trade. | Settlement Service | Account Service | Phase 4 | In progress: saga logic built and tested; real Account Service call pending |
| 12 | As a trader, I want my account balance to stay correct even if part of the system fails mid-trade, so that I never end up in a broken, inconsistent state. | Settlement Service | Account Service | Phase 4 | In progress: saga logic built and tested; real Account Service call pending |
| 13 | As a trader, I want to see a near-instant notification when my order fills, so that I know the outcome without refreshing manually. | Notification Service | Matching Engine, Settlement Service | Phase 4 | Not started |
| 14 | As a trader, I want to see my current holdings and cash balance update after a trade, so that my portfolio always reflects reality. | Portfolio Service | Settlement Service | Phase 5 | In progress: projection and replay built and tested; Kafka and persistence pending |
| 15 | As a trader, I want to view my order history and past fills, so that I can review what I've traded. | Portfolio Service | Order Service | Phase 5 | Not started |
| 16 | As a trader, I want to see what my portfolio looked like at a past point in time, so that I can track how my holdings have changed. | Portfolio Service | n/a | Phase 5 | In progress: projection and replay built and tested; Kafka and persistence pending |
| 17 | As a trader, I want the platform to keep working even if the live market data feed goes down, so that I can still place and fill orders. | Market Data Service | Matching Engine | Phase 6 | Not started |
| 18 | As a trader, I want the system to stay responsive even if one internal service is slow or down, so that a single failure doesn't take down the whole platform. | Settlement Service, Order Service | All services (via Resilience4j) | Phase 7 | Not started |
| 19 | As a trader, I want my configuration/rate limits to be updatable without downtime, so that the platform can be tuned without interrupting trading. | Config Server | All services | Phase 7 | Not started |
| 20 | As an operator, I want to see system-wide metrics (order throughput, matching latency, error rates), so that I can tell whether the platform is healthy. | All services | Prometheus, Grafana | Phase 8 | Not started |
| 21 | As an operator, I want to trace a single order's full journey across every service it touches, so that I can debug slow or failed trades quickly. | All services | OpenTelemetry, Jaeger | Phase 8 | Not started |
| 22 | As an operator, I want automated proof that no account ever goes negative and no trade is ever double-settled, so that I can trust the system's correctness under load, not just assume it. | Eval harness | Matching Engine, Settlement Service | Phase 9 | In progress: invariant eval built against in-memory services |
| 23 | As an operator, I want to intentionally kill a service mid-trade and watch the system self-heal, so that I have real evidence the saga's compensation logic works. | Eval harness | Settlement Service | Phase 9 | Not started |
| 24 | As an operator, I want the entire platform deployable and destroyable with one command, so that I only pay for AWS infrastructure while I'm actually using it. | n/a | Terraform, EKS, all services | Phase 10 | Not started |

## Coverage check

Use this to confirm every planned service has at least one real user story driving its existence; a service with no row here is a service without a justified reason to exist yet.

| Service | Story #s it appears in |
|---|---|
| API Gateway | 1 |
| Account Service | 1, 2, 6, 11, 12 |
| Order Service | 4, 5, 6, 7, 8, 15 |
| Matching Engine | 4, 5, 8, 9, 10, 13, 17, 18 |
| Settlement Service | 11, 12, 13, 14, 18, 22, 23 |
| Portfolio Service | 14, 15, 16 |
| Market Data Service | 3, 17 |
| Notification Service | 13 |
| Config Server | 19 |
| Eval harness | 22, 23 |

## How to use this file

- Before starting work on any service, check this table for the stories it's responsible for; that's the acceptance criteria, not just "build the CRUD."
- When a story's implementation is done and verified (not just compiling; actually demonstrated working), flip its **Status** column from `Not started` to `In progress` or `Done`.
- If a new user need comes up while building, add it here first, map it to a service and phase, before writing code for it. This keeps the roadmap and the actual work honest with each other.
