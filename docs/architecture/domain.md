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
| Velocity | How many payments a merchant makes within a short time. |
| Saga | The steps that take a payment through risk and the provider, stored so they survive a restart. |
| Provider operation | One charge or refund at the provider. Its ID is also the provider's idempotency key. |
| Rule set | A published, immutable version of all risk rules. |
| Review | An analyst's final decision on a payment that the rules held back. |
| Journal | A balanced set of debits and credits that records one movement of money. Never changed. |
| Clearing account | What the processor has collected and still owes us. |
| Merchant payable | What we owe a merchant. |
| Adjustment | A journal a person posts to correct earlier ones. |
| Balance projection | Stored account balances, derived from the journals. |
| Refund | A return of all or part of a captured payment. A record of its own. |
| Refundable amount | Captured, minus refunded, minus what is set aside for pending refunds. |
| Webhook endpoint | A merchant's URL that receives events, once it has proven that it wants them. |
| Delivery | One event for one endpoint, with all attempts to send it. |
| Replay | Sending a finished delivery again, with the same ID and content. |
| Signing secret | Key shared with one endpoint, by which it recognises genuine webhooks. |
| Settlement file | The provider's list of all money it moved for us in a period. |
| Reconciliation | Comparing settlement files with our own records, in both directions. |
| Exception | A difference that reconciliation found, until it disappears or an analyst decides. |
| Resolution | An analyst's confirmation of what the files show about an unknown outcome. |
| Clock tolerance | How far the provider's clock and ours may differ. 5 minutes. |
| Unknown outcome | The provider was asked and no answer arrived. Neither success nor failure. |

## Payment states

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> VALIDATING
    VALIDATING --> PENDING_RISK
    PENDING_RISK --> PENDING_REVIEW
    PENDING_RISK --> PENDING_PROCESSOR
    PENDING_RISK --> DECLINED
    PENDING_REVIEW --> PENDING_PROCESSOR
    PENDING_REVIEW --> DECLINED
    PENDING_REVIEW --> CANCELLED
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
    CREATED --> CANCELLED
    VALIDATING --> CANCELLED
    PENDING_RISK --> CANCELLED
```

`PaymentTransitionPolicy` implements this diagram and `PaymentStateMachineTest` checks every pair of
states. Nothing returns to `PENDING_PROCESSOR`, because that would submit a payment twice.

A refunded payment stays `CAPTURED` and shows how much was refunded. See
[ADR 0021](../adr/0021-refunds-are-separate-from-the-payment.md).

## Refund states

```mermaid
stateDiagram-v2
    [*] --> PENDING_PROCESSOR
    PENDING_PROCESSOR --> SUCCEEDED
    PENDING_PROCESSOR --> DECLINED
    PENDING_PROCESSOR --> PROCESSING_UNKNOWN
    PENDING_PROCESSOR --> FAILED_REQUIRES_REVIEW
    PROCESSING_UNKNOWN --> SUCCEEDED
    PROCESSING_UNKNOWN --> DECLINED
    PROCESSING_UNKNOWN --> FAILED_REQUIRES_REVIEW
    FAILED_REQUIRES_REVIEW --> SUCCEEDED
    FAILED_REQUIRES_REVIEW --> DECLINED
```

The amount is set aside when the refund is requested. `SUCCEEDED` uses it up and `DECLINED` frees it.
In every other state it stays set aside, because the money may already be gone.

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
| A payment has one provider operation, however often it is requested | The saga keeps its ID. Unique operation ID and provider key in `provider_operations`. |
| A charge that may have happened is never submitted blindly | `IN_FLIGHT` is saved before the call. Only a lookup that finds nothing allows another submission. |
| Only the current worker records a result | Version check on `provider_operations` |
| Cancelling and charging exclude each other | The payment row lock, held by cancellation and every saga step |
| A payment has one risk decision | Primary key on `risk_decisions` |
| Decisions, reviews, risk levels and published rules never change | Triggers |
| A merchant cannot outrun the velocity rules | The count and the decision share a transaction, and the counter's row lock makes them take turns |
| Declined money does not use up the daily limit | Released in the transaction that declines |
| A journal balances in every currency | `Journal`, and a database trigger at commit |
| A posted journal never changes | Triggers refuse updates and deletes. The stated line count refuses later additions. |
| An operation is posted once | Unique `source_operation_id`, claimed in the posting's transaction |
| Balances match the journals | Updated in the same transaction, checked every 5 minutes, rebuildable |
| Refunds never exceed the captured amount, even simultaneous ones | The payment row lock, held by every refund step, and a check constraint on the payment |
| A refund happens once | Its ID is the provider's idempotency key and the ledger's operation ID |
| Only a captured payment is refunded, in its own currency | `Payment.reserveRefund`. A refund request has no currency of its own. |
| A webhook outage cannot delay a payment | Payment Service only publishes events. Notification Service queues and sends them on its own. |
| An event reaches each active endpoint at least once, unless its attempts run out | One row per event and endpoint, stored with the inbox entry |
| Only one worker decides a delivery | A lease, and a version check when saving the result |
| A merchant reaches only its own endpoints and deliveries | `merchant_id` in every query |
| A settlement file is imported once | Unique checksum of imported files |
| Every row is matched or has a category | A file commits only if no row is left unjudged. A check constraint lists the results. |
| Each row, and each missing operation, has at most one exception | Unique keys on `reconciliation_exceptions` |
| A record and a row that arrive together find each other | An advisory lock makes imports, events and decisions take turns |
| Only an unknown outcome can be resolved, and only once | `ExceptionService`, and a conditional update of `provider_operations` |
| Decisions on exceptions never change | Append-only `exception_decisions` |
| Privileged changes are always audited | Audit row in the same transaction, protected by a trigger |
