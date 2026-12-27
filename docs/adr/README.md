# Architecture decisions

| ADR | Decision | Status |
|---|---|---|
| [0001](0001-monorepo.md) | Monorepo | Accepted |
| [0002](0002-ecs-fargate-before-eks.md) | ECS Fargate before EKS | Accepted, implemented in Phase 7 |
| [0003](0003-one-database-and-owner-per-service.md) | One database and owner per service | Accepted |
| [0004](0004-kafka-topics-and-partition-keys.md) | Kafka topics and partition keys | Accepted |
| [0005](0005-json-schema-for-contracts.md) | JSON Schema for contracts | Accepted |
| [0006](0006-polling-outbox-before-cdc.md) | Polling outbox before CDC | Accepted |
| [0007](0007-saga-orchestration.md) | Saga orchestration | Accepted |
| [0008](0008-a-provider-timeout-is-an-unknown-outcome.md) | A provider timeout is an unknown outcome | Accepted |
| [0009](0009-immutable-ledger-with-a-rebuildable-balance.md) | Immutable ledger with a rebuildable balance | Accepted |
| [0010](0010-no-redis-yet.md) | No Redis yet | Accepted |
| [0011](0011-api-keys-for-merchants-oidc-later-for-people.md) | API keys for merchants, OIDC later for people | Accepted, operator part is interim |
| [0012](0012-rolling-ecs-deployment-before-blue-green.md) | Rolling ECS deployment before blue/green | Proposed, for Phase 7 |
| [0013](0013-event-retention-and-dlq-replay.md) | Event retention and DLQ replay | Accepted, retention and replay tooling still to build |
| [0014](0014-availability-and-disaster-recovery.md) | Availability and disaster recovery | Proposed, for Phase 7 |
| [0015](0015-merchant-reference-is-unique-per-merchant.md) | Merchant reference is unique per merchant | Accepted, please confirm |
| [0016](0016-embedded-postgresql-and-kafka-instead-of-docker.md) | Embedded PostgreSQL and Kafka instead of Docker | Accepted, please confirm |
| [0017](0017-jdbcclient-instead-of-jpa.md) | JdbcClient instead of JPA | Accepted |
| [0018](0018-spring-boot-3-5.md) | Spring Boot 3.5 | Accepted, please confirm |
| [0019](0019-risk-counts-and-decides-in-one-transaction.md) | Risk counts and decides in one transaction | Accepted |
| [0020](0020-a-separate-state-for-risk-review.md) | A separate state for risk review | Accepted, please confirm |
| [0021](0021-refunds-are-separate-from-the-payment.md) | Refunds are separate from the payment | Accepted, please confirm |
| [0022](0022-notification-service-owns-webhooks.md) | Notification Service owns webhooks | Accepted |
| [0023](0023-webhook-signatures-and-secrets.md) | Webhook signatures and secrets | Accepted |
| [0024](0024-webhook-targets-must-be-public.md) | Webhook targets must be public | Accepted |
| [0025](0025-reconcile-against-operation-events.md) | Reconcile against operation events | Accepted |
| [0026](0026-a-person-confirms-unknown-outcomes.md) | A person confirms unknown outcomes | Accepted, please confirm |
| [0027](0027-a-settlement-file-is-all-or-nothing.md) | A settlement file is all or nothing | Accepted |
