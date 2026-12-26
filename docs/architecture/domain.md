# Domain

## Glossary

| Term | Meaning |
|---|---|
| Merchant | Business that accepts payments. Has one currency and its own limits. |
| API credential | Merchant key `ppk_<prefix>.<secret>`. Only a hash of the secret is stored. |
| Payment | A merchant's intent to collect an amount, and everything that happens to it. |
| Merchant reference | The merchant's own order identifier. Unique per merchant. |
| Minor units | Integer amounts in the smallest unit: INR 125.50 is 12550. |
| Idempotency key | Client-chosen key that makes retrying a command safe. |
| Request fingerprint | SHA-256 of an operation and its parsed parameters. |
| Provider boundary | Entry to `PENDING_PROCESSOR`. After it, money may have moved. |
| Outbox | Table of events written with the state change they describe, then published. |
| Inbox | Table of event IDs a consumer has already processed. |
| Dead letter | Message set aside after its processing failed for good. |
| Velocity | How many payments, and how much money, a merchant takes per minute. |
| Unknown outcome | The provider was asked and no answer arrived. Neither success nor failure. |

## Payment states

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> VALIDATING
    VALIDATING --> PENDING_RISK
    PENDING_RISK --> PENDING_PROCESSOR
    PENDING_RISK --> DECLINED
    PENDING_PROCESSOR --> AUTHORIZED
    PENDING_PROCESSOR --> CAPTURED
    PENDING_PROCESSOR --> DECLINED
    PENDING_PROCESSOR --> PROCESSING_UNKNOWN
    PROCESSING_UNKNOWN --> AUTHORIZED
    PROCESSING_UNKNOWN --> CAPTURED
    PROCESSING_UNKNOWN --> DECLINED
    PROCESSING_UNKNOWN --> FAILED_REQUIRES_REVIEW
    FAILED_REQUIRES_REVIEW --> AUTHORIZED
    FAILED_REQUIRES_REVIEW --> CAPTURED
    FAILED_REQUIRES_REVIEW --> DECLINED
    AUTHORIZED --> CAPTURED
    CAPTURED --> PARTIALLY_REFUNDED
    CAPTURED --> REFUNDED
    PARTIALLY_REFUNDED --> REFUNDED
    CREATED --> CANCELLED
    VALIDATING --> CANCELLED
    PENDING_RISK --> CANCELLED
```

`PaymentTransitionPolicy` implements this diagram and `PaymentStateMachineTest` checks every pair of
states. Nothing returns to `PENDING_PROCESSOR`, because that would submit a payment twice.

## Refund states (Phase 5)

```mermaid
stateDiagram-v2
    [*] --> REQUESTED
    REQUESTED --> PENDING_PROCESSOR
    PENDING_PROCESSOR --> SUCCEEDED
    PENDING_PROCESSOR --> DECLINED
    PENDING_PROCESSOR --> PROCESSING_UNKNOWN
    PROCESSING_UNKNOWN --> RESOLVED
```

## Invariants and what enforces them

| Invariant | Enforced by |
|---|---|
| One key and one request make one payment | Primary key on `idempotency_records`, claimed in the payment's transaction |
| One key with a different request conflicts | Fingerprint comparison |
| A merchant reaches only its own payments | `merchant_id` in every repository query |
| Daily volume stays within the limit | Conditional update of one `merchant_daily_usage` row |
| Only legal state changes happen | `PaymentTransitionPolicy`, plus a version check on update |
| A payment and its event commit together | The outbox refuses to write outside a transaction |
| An event counts as published only after Kafka acknowledges it | `OutboxRelay` |
| Events of one payment stay in order | The relay's claim query, and the payment ID as partition key |
| A repeated event has no further effect | Primary key on `inbox_processed_events`, written with the effect |
| Privileged changes are always audited | Audit row in the same transaction, protected by a trigger |

The provider, ledger and refund invariants arrive with their phases.
