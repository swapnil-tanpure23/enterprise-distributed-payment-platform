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
| 5–8 | Refunds and webhooks, reconciliation, AWS, readiness | Not started |

## Requirements

JDK 21 on the `PATH`. Maven comes from the wrapper, and PostgreSQL and Kafka from Maven Central, so
nothing else needs installing, Docker included. Allow about 1.5 GB of free memory to run everything.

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

| Service | API | Health and metrics |
|---|---|---|
| Merchant Service | http://localhost:8081 | http://localhost:9081/actuator |
| Payment Service | http://localhost:8082 | http://localhost:9082/actuator |
| Risk Service | http://localhost:8083 | http://localhost:9083/actuator |
| Processor Adapter | none, driven by events | http://localhost:9084/actuator |
| Ledger Service | http://localhost:8085 | http://localhost:9085/actuator |
| Provider simulator | http://localhost:18080 | none |

The payment method token decides how a payment ends. The
[simulator README](platform/provider-simulator/README.md) lists the tokens, including a lost answer
and a provider that is down.

## Layout

| Path | Contents |
|---|---|
| `services/` | One directory per service: `domain`, `application`, `adapter`, `config` |
| `libs/shared-kernel` | Identifiers and currency codes, with no framework dependency |
| `libs/web-support` | Correlation IDs, problem details, request limits |
| `libs/messaging` | Event envelope, outbox, inbox, retries and dead letters |
| `libs/test-support` | Embedded PostgreSQL and Kafka, and OpenAPI checks for tests |
| `contracts/openapi` | Published API contracts, checked by the tests |
| `contracts/events` | Event schemas, examples and the topic list, checked at run time |
| `platform/` | Provider simulator, local database, local Kafka and scripts |
| `docs/` | [Domain](docs/architecture/domain.md), [architecture](docs/architecture/overview.md), [decisions](docs/adr/README.md), [threat model](docs/threat-model/threat-model.md), [open questions](docs/open-questions.md) |
