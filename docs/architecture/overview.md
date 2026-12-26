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
    payment -.->|outbox| kafka{{Kafka}}
    kafka -.-> risk[Risk Service]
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
   4. Reserve the amount against the daily limit.
3. The response is `202 Accepted`. Any failure in step 2 rolls everything back, including the claim.

## When something fails

| Failure | Result |
|---|---|
| Merchant Service is down or slow | `503` after at most 3 seconds, unless the key is cached. Nothing is written. |
| Database is down | `500`, and readiness turns unhealthy. |
| The client never receives the response | Retrying with the same key returns the original response. |
| The process dies mid-request | PostgreSQL rolls the transaction back. The client retries. |

## Known limits

- A revoked key or suspended merchant can keep working for up to 30 seconds.
- All of a merchant's payments in a day update one usage row, which caps throughput per merchant.
  Phase 8 load tests will measure that cap.
- There is no rate limiting or circuit breaker yet.
- Idempotency records are never deleted yet. Cleanup needs terminal payment states first.
