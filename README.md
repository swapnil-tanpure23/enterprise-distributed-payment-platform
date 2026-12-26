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
| 2 | Kafka, outbox, inbox, DLQ | Not started |
| 3–8 | Risk and provider, ledger, refunds, reconciliation, AWS, readiness | Not started |

Accepted payments stop at `PENDING_RISK` until Phase 3 adds risk evaluation.

## Requirements

JDK 21 on the `PATH`. Maven comes from the wrapper and PostgreSQL from Maven Central, so neither
Docker nor a database installation is needed.

## Build and test

```powershell
.\mvnw.cmd verify
```

This compiles with warnings as errors, checks formatting, and runs every test, including
integration tests against a real PostgreSQL. Fix formatting with `.\mvnw.cmd spotless:apply`.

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
in `.local\postgres`. The local database trusts connections from this machine without checking
passwords, so it is for development only.

| Service | API | Health and metrics |
|---|---|---|
| Merchant Service | http://localhost:8081 | http://localhost:9081/actuator |
| Payment Service | http://localhost:8082 | http://localhost:9082/actuator |

## Layout

| Path | Contents |
|---|---|
| `services/` | One directory per service: `domain`, `application`, `adapter`, `config` |
| `libs/shared-kernel` | Identifiers and currency codes, with no framework dependency |
| `libs/web-support` | Correlation IDs, problem details, request limits |
| `libs/test-support` | Embedded PostgreSQL and OpenAPI payload checks for tests |
| `contracts/openapi` | Published API contracts, checked by the tests |
| `platform/` | Local database and scripts |
| `docs/` | [Domain](docs/architecture/domain.md), [architecture](docs/architecture/overview.md), [decisions](docs/adr/README.md), [threat model](docs/threat-model/threat-model.md), [open questions](docs/open-questions.md) |
