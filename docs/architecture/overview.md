# Architecture

## Context

```mermaid
flowchart LR
    merchant([Merchant system]) -->|payments| platform[Payment platform]
    operator([Platform operators]) -->|merchants, limits, keys| platform
    platform -.->|Phase 3| provider[Provider simulator]
    platform -.->|Phase 5| webhook[Merchant webhook endpoint]
```

## Containers

Solid lines exist today. Dashed lines are planned.

```mermaid
flowchart TB
    client([Merchant system]) --> payment[Payment Service]
    admin([Operator]) --> merchant[Merchant Service]
    payment -->|verify API key| merchant
    payment --> pdb[(Payment DB)]
    merchant --> mdb[(Merchant DB)]
    payment -->|outbox relay| kafka{{Kafka}}
    kafka -->|payment events| risk[Risk Service]
    risk --> rdb[(Risk DB)]
    kafka -.-> processor[Processor Adapter]
    kafka -.-> ledger[Ledger Service]
    kafka -.-> notification[Notification Service]
    s3[(S3)] -.-> reconciliation[Reconciliation Service]
```

## Creating a payment

1. The API key is verified by Merchant Service. A success is cached for 30 seconds.
2. One database transaction then does the rest:
   1. Claim the idempotency key. If it is taken, wait for its owner, then replay or conflict.
   2. Check merchant status, currency and per-transaction limit.
   3. Insert the payment and its first transitions.
   4. Record a `payment.created` event in the outbox.
   5. Reserve the amount against the daily limit.
3. The response is `202 Accepted`. Any failure in step 2 rolls everything back, including the claim
   and the event.

## From payment to other services

```mermaid
sequenceDiagram
    participant P as Payment Service
    participant D as Payment DB
    participant R as Outbox relay
    participant K as Kafka
    participant V as Risk Service
    participant E as Risk DB
    P->>D: One transaction: payment and event
    R->>D: Lease unpublished events
    R->>K: Publish, keyed by payment ID
    K-->>R: Acknowledge
    R->>D: Mark published
    K->>V: Deliver
    V->>E: One transaction: inbox entry and velocity count
    V->>K: Commit offset
```

- The relay runs inside Payment Service. Several replicas can run it safely.
- An event waits while an earlier one for the same payment is unpublished, which preserves order.
- The event carries the request's correlation ID and trace, so logs link across services.
- Risk Service counts accepted payments per merchant and minute. Phase 3 rules will use the counts.
- Only `payment.created` exists so far. Cancellation publishes nothing until a consumer needs it.

## What a consumer does with a failed message

| Cause | Action |
|---|---|
| The event breaks its contract | Dead-letter at once |
| The consumer's own database is unavailable | Retry until it returns, at most 30 seconds apart |
| Anything else | Retry 5 times with growing delays, then dead-letter |

Dead letters go to `<topic>.<consumer group>.dlq`. Headers hold the original topic, partition and
offset, the event ID, an error category, and the first and last failure times.

## When something fails

| Failure | Result |
|---|---|
| Merchant Service is down or slow | `503` after at most 3 seconds, unless the key is cached. Nothing is written. |
| Database is down | `500`, and readiness turns unhealthy. |
| The client never receives the response | Retrying with the same key returns the original response. |
| The process dies mid-request | PostgreSQL rolls the transaction back. The client retries. |
| Kafka is down | Payments are still accepted. Events wait in the outbox and are retried up to a minute apart. |
| The relay dies after Kafka acknowledged | Its lease expires within 60 seconds and the event is published again. Consumers discard the repeat. |
| A consumer dies after its database commit | The message is delivered again and the inbox discards it. |
| A consumer is killed | Kafka notices after 45 seconds and gives its partitions to another. |

## Known limits

- A revoked key or suspended merchant can keep working for up to 30 seconds.
- All of a merchant's payments in a day update one usage row, which caps throughput per merchant.
  Phase 8 load tests will measure that cap.
- There is no rate limiting or circuit breaker yet.
- Idempotency records, published outbox rows and inbox entries are never deleted yet. Inbox entries
  must outlive the longest possible replay. See ADR 0013.
- There is no tool yet for replaying dead letters.
