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
| Is the added state `PENDING_REVIEW` right for payments a risk analyst has to decide? The blueprint has none. | Yes, see ADR 0020 | Now |
| Should a held payment expire if nobody decides? | No, it waits | Now |
| Is manual capture wanted? The blueprint has the field but no capture endpoint. | Automatic only | Now |
| What are the risk thresholds? | Samples: INR review from 50,000 and decline from 500,000. Per merchant in 5 minutes, review from 100 payments and decline from 500. Review from the 5th identical attempt in 10 minutes. | Before real use |
| Are platform fees charged, and how much? | None | Now |
| Must a second person approve a ledger adjustment? | No, one finance analyst is enough | Before real use |
| Does a refund change the payment's status? Section 3.1 says yes and 3.2 says no. | It stays `CAPTURED` and shows refund totals, see ADR 0021 | Now |
| May a suspended merchant still refund? | Yes, so that customers get their money back | Now |
| Is there a time limit for refunds? | No | Now |
| Does a refund free up the merchant's daily limit? | No | Now |
| May every API key refund and replay webhooks, or are scopes needed? | Every key of the merchant may | Before real use |
| Should an endpoint that keeps failing be switched off? | No | Before real use |
| What is the layout of a real provider's settlement file? | Our own CSV, see the simulator README | A real provider |
| May the files settle an unknown outcome without a person? | No, a finance analyst confirms each one | Before real use |
| How far may the provider's clock and ours differ? | 5 minutes | Before real use |
| How long are settlement files kept? | Forever, nothing deletes them | Phase 7 |

## Work no blueprint phase includes

| Item | Suggestion |
|---|---|
| Identity provider for operators and merchant users | Keycloak, as its own step |
| API gateway and rate limiting | With Phase 7 |
| Operations search and dead-letter replay APIs | With the phase that creates each need |
| Web user interface | None, API only |

## Needed for Phase 7

An AWS account and region, a monthly budget cap, a domain name if HTTPS on a custom name is wanted,
and a GitHub repository. Never put AWS keys in this repository or in chat. Deployment uses GitHub
OIDC, which needs no stored keys.
