# Open questions

Each has a default, so work can continue without an answer.

## Platform

| Question | Default |
|---|---|
| Move to a supported Spring Boot 4.x now? Free support for 3.x has ended. | Stay on 3.5.16 |
| Will Docker be installed? The machine has about 7 GB of memory. | Embedded PostgreSQL and Kafka, as used now |
| How long are published events and inbox entries kept? | 7 days for events, 30 for the inbox |

## Product rules

| Question | Default | Needed by |
|---|---|---|
| May a merchant reuse an order reference after a decline or cancellation? | No | Now |
| Does each merchant use a single currency? | Yes | Now |
| Which time zone defines the daily limit? | UTC | Now |
| What state is a payment in while a risk analyst reviews it? The blueprint has none. `FAILED_REQUIRES_REVIEW` does not fit: it also covers unknown provider outcomes, where approving must not submit again. | Add `PENDING_REVIEW` | Phase 3 |
| Is manual capture wanted? The blueprint has the field but no capture endpoint. | Automatic only | Phase 3 |
| What are the risk thresholds? | Sample rules in seed data | Phase 3 |
| Are platform fees charged, and how much? | None | Phase 4 |
| Does a refund change the payment's status? Section 3.1 says yes and 3.2 says no. | Keep `CAPTURED` and show refund totals separately | Phase 5 |
| What is the layout of the settlement file? | A CSV we define | Phase 6 |

## Work no blueprint phase includes

| Item | Suggestion |
|---|---|
| Identity provider for operators and merchant users | Keycloak, after Phase 3 |
| API gateway and rate limiting | With Phase 7 |
| Operations search, risk review, webhook and dead-letter replay APIs | With the phase that creates each need |
| Web user interface | None, API only |

## Needed for Phase 7

An AWS account and region, a monthly budget cap, a domain name if HTTPS on a custom name is wanted,
and a GitHub repository. Never put AWS keys in this repository or in chat. Deployment uses GitHub
OIDC, which needs no stored keys.
