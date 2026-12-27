# Distributed Payment Platform

[![ci](https://github.com/swapnil-tanpure23/enterprise-distributed-payment-platform/actions/workflows/ci.yml/badge.svg)](https://github.com/swapnil-tanpure23/enterprise-distributed-payment-platform/actions/workflows/ci.yml)

An educational, failure-aware payment platform in Java 21 and Spring Boot. It handles simulator
tokens only: no real cards, banks or money. The full specification is
[docs/blueprint.md](docs/blueprint.md).

## Status

| Phase | Scope | State |
|---|---|---|
| 0 | Engineering foundation | Done |
| 1 | Merchant and payment slice without Kafka | Done |
| 2 | Kafka, outbox, inbox, DLQ | Done |
| 3 | Risk decisions, provider adapter, payment saga | Done |
| 4 | Double-entry ledger with rebuildable balances | Done |
| 5 | Refunds and signed webhooks | Done |
| 6 | Settlement file reconciliation | Done |
| 7–8 | AWS, readiness | Not started |

## Requirements

JDK 21 on the `PATH`. Maven comes from the wrapper, and PostgreSQL and Kafka from Maven Central, so
nothing else needs installing, Docker included. Allow about 1.7 GB of free memory to run everything.

## Build and test

```powershell
.\mvnw.cmd verify
```

This compiles with warnings as errors, checks formatting, and runs every test, including
integration tests against a real PostgreSQL and Kafka. Fix formatting with `.\mvnw.cmd spotless:apply`.

## Run locally (Windows)

```powershell
.\platform\scripts\start-local.ps1
```

```powershell
.\tests\e2e\smoke.ps1
```

```powershell
.\platform\scripts\stop-local.ps1
```

The first start generates random passwords in `.local\secrets.json`, which Git ignores. Data is kept
in `.local`. The local database trusts connections from this machine without checking passwords, so it
is for development only.

If a service stops during startup and its log says `Failed to introspect Class` or `Unresolved
compilation`, VS Code has compiled into `target` at the same time as Maven. Run `.\mvnw.cmd clean`,
then start again.

| Service | API | Health and metrics |
|---|---|---|
| Merchant Service | http://localhost:8081 | http://localhost:9081/actuator |
| Payment Service | http://localhost:8082 | http://localhost:9082/actuator |
| Risk Service | http://localhost:8083 | http://localhost:9083/actuator |
| Processor Adapter | none, driven by events | http://localhost:9084/actuator |
| Ledger Service | http://localhost:8085 | http://localhost:9085/actuator |
| Notification Service | http://localhost:8086 | http://localhost:9086/actuator |
| Reconciliation Service | http://localhost:8087 | http://localhost:9087/actuator |
| Provider simulator | http://localhost:18080 | none |

The payment method token decides how a payment and its refunds end. The
[simulator README](platform/provider-simulator/README.md) lists the tokens, including a lost answer
and a provider that is down.

## Receive webhooks

1. Add an endpoint with `POST /api/v1/webhook-endpoints`. The answer contains the signing secret, once.
2. Call `POST /api/v1/webhook-endpoints/{id}/verify`. The endpoint gets a `webhook.verification` message
   and must answer with JSON that repeats `data.challenge` as `challenge`.
3. Check every message as [Standard Webhooks](https://www.standardwebhooks.com) describes. Answer with
   a 2xx status within 10 seconds, and do slow work afterwards.
4. Ignore a `webhook-id` you have already handled. Messages can repeat and arrive out of order.

[webhook-receiver.ps1](tests/e2e/webhook-receiver.ps1) is a small example that answers the challenge.

## Reconcile a settlement file

The smoke test does all of this with a falsified file and then the correct one.

1. Get a file from the simulator: `GET http://localhost:18080/v1/settlements?from=...&to=...`. The
   [simulator README](platform/provider-simulator/README.md#settlement-file) describes the format.
2. Put it into `.local\reconciliation\input` under a name that ends in `.csv`. Write it under another
   name first and rename it, so that no half-written file is read. It is imported within a second.
3. As `finance-analyst`, read the report at `GET /api/v1/reconciliation/files/{id}` and the differences
   at `GET /api/v1/reconciliation/exceptions?status=OPEN`.
4. `resolve` settles a payment or refund whose outcome was unknown. `close` ends everything else.

## Layout

| Path | Contents |
|---|---|
| `services/` | One directory per service: `domain`, `application`, `adapter`, `config` |
| `libs/shared-kernel` | Identifiers and currency codes, with no framework dependency |
| `libs/web-support` | Correlation IDs, problem details, request limits |
| `libs/merchant-auth` | API key checks for services that merchants call |
| `libs/messaging` | Event envelope, outbox, inbox, retries and dead letters |
| `libs/test-support` | Embedded PostgreSQL and Kafka, and OpenAPI checks for tests |
| `contracts/openapi` | Published API contracts, checked by the tests |
| `contracts/events` | Event schemas, examples and the topic list, checked at run time |
| `platform/` | Provider simulator, local database, local Kafka and scripts |
| `tests/e2e` | Smoke test against the running system |
| `docs/` | [Domain](docs/architecture/domain.md), [architecture](docs/architecture/overview.md), [decisions](docs/adr/README.md), [threat model](docs/threat-model/threat-model.md), [open questions](docs/open-questions.md) |
