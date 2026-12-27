# Architecture

## Context

```mermaid
flowchart LR
    merchant([Merchant system]) -->|payments| platform[Payment platform]
    operator([Platform operators]) -->|merchants, limits, keys| platform
    analyst([Risk analysts]) -->|reviews, risk levels| platform
    finance([Finance analysts]) -->|balances, corrections, differences| platform
    platform -->|charges, refunds| provider[Provider simulator]
    provider -->|settlement files| platform
    platform -->|signed webhooks| webhook[Merchant webhook endpoint]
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
    analyst([Risk analyst]) --> risk[Risk Service]
    payment <-->|commands out, answers in| kafka{{Kafka}}
    kafka <-->|evaluations| risk
    risk --> rdb[(Risk DB)]
    kafka <-->|provider operations| processor[Processor Adapter]
    processor --> odb[(Processor DB)]
    processor -->|HTTP| provider[Provider simulator]
    kafka <-->|postings| ledger[Ledger Service]
    ledger --> ldb[(Ledger DB)]
    finance([Finance analyst]) --> ledger
    kafka -->|status changes| notification[Notification Service]
    client -->|endpoints, replays| notification
    notification -->|verify API key| merchant
    notification --> ndb[(Notification DB)]
    notification -->|HTTPS| webhook([Merchant webhook endpoint])
    kafka <-->|operation results, resolutions| reconciliation[Reconciliation Service]
    finance --> reconciliation
    reconciliation --> cdb[(Reconciliation DB)]
    files[(Settlement files)] --> reconciliation
    files -.-|Phase 7| s3[(S3)]
```

## Creating a payment

1. The API key is verified by Merchant Service. A success is cached for 30 seconds.
2. One database transaction then does the rest:
   1. Claim the idempotency key. If it is taken, wait for its owner, then replay or conflict.
   2. Check merchant status, currency and per-transaction limit.
   3. Insert the payment and its first transitions.
   4. Start the saga, and record `payment.created` and the risk request in the outbox.
   5. Reserve the amount against the daily limit.
3. The response is `202 Accepted`. Any failure in step 2 rolls everything back, including the claim
   and the events.

## The payment saga

Payment Service orchestrates. Every arrow is a Kafka message sent through an outbox.

```mermaid
sequenceDiagram
    participant P as Payment Service
    participant R as Risk Service
    participant A as Processor Adapter
    participant X as Provider
    participant L as Ledger Service
    P->>R: risk.evaluation.requested
    R->>P: risk.evaluation.completed
    opt Held for review
        R->>P: risk.review.completed
    end
    P->>A: processor.operation.requested
    A->>X: Charge, keyed by operation ID
    opt No clear answer
        A->>P: processor.operation.unknown
        A->>X: Look the charge up
    end
    A->>P: processor.operation.completed
    opt Captured
        P->>L: ledger.posting.requested
        L->>P: ledger.posting.completed
    end
```

- Each step is one transaction: note the event as handled, move the payment, update the saga and
  store the next request. A restart at any point resumes from the database.
- If no answer comes within 30 seconds, the saga asks again, ever less often, up to every 10 minutes.
  It repeats the same payment ID or operation ID, and the receiver repeats its answer instead of
  deciding or charging twice.
- Held payments wait for a person, without a time limit.
- An answer that comes too late is ignored. One that contradicts a settled payment, or names another
  operation, is dead-lettered and changes nothing.
- A payment is `CAPTURED` as soon as the provider says so, because the money has moved. The saga ends
  only once the ledger has recorded it.
- The merchant sees `RISK_DECLINED`, but not which rule caused it.
- No service consumes `payment.created`. Webhooks report outcomes only.

## Charging at most once

`provider_operations` holds one row per charge or refund, and both follow the same rules. No transaction is open during a provider call.

| Row status | Meaning | Next |
|---|---|---|
| `REQUESTED` | Certainly not executed | Save `IN_FLIGHT`, then submit |
| `IN_FLIGHT` | Being submitted. If the worker dies, the charge may exist. | Once the lease ends: `UNKNOWN` |
| `UNKNOWN` | May have been executed | Look it up. Submit again, with the same key, only if the provider does not know it. |
| `CAPTURED`, `REFUNDED`, `DECLINED` | The provider's verdict | None |
| `FAILED` | Certainly not executed, and tries ran out | None |
| `UNRESOLVED` | Lookups ran out | Reconciliation shows what happened, and a finance analyst confirms it |

Only a refused connection or the provider's documented "not executed" answer counts as certain.
Timeouts, broken connections and any other answer are ambiguous. Each claim raises the row's
version, so a worker that lost its lease cannot record a result.

## Refunds

A refund runs inside Payment Service, over the same topics, adapter and ledger as a charge.

1. One transaction locks the payment, checks the refundable amount, sets the amount aside, stores the
   refund and requests it from the adapter. The response is `202 Accepted`.
2. The adapter refunds the original charge, with the refund ID as the provider's idempotency key.
3. The answer settles the refund. If it succeeded, the ledger is asked for the reverse journal.

Simultaneous refunds of one payment take turns at step 1, so each sees what the others have taken.
Unanswered requests are repeated, as in the payment saga.

## Webhooks

```mermaid
sequenceDiagram
    participant P as Payment Service
    participant N as Notification Service
    participant M as Merchant endpoint
    P->>N: payment.status.changed, refund.status.changed
    N->>N: Queue one delivery per active endpoint
    loop Until accepted, at most 16 times
        N->>M: Signed POST
        M->>N: 2xx, or anything else
    end
```

- Merchants hear when a payment or refund reaches an outcome, for example `payment.captured` or
  `refund.succeeded`.
- Any answer but 2xx, or none within 10 seconds, counts as a failure. The waits grow from 5 seconds to
  6 hours and vary randomly, so that endpoints that failed together are not all retried together.
- At most 64 requests run at once, and 2 per endpoint. A slow endpoint cannot hold up the others.
- Every attempt is stored with its time, duration and result, but not with the merchant's answer.
- A merchant can replay its own finished deliveries. The audit log names the API key that asked.
- Before connecting, the host is resolved once. If any of its addresses is not public, nothing is sent.
  The connection then uses those checked addresses. Redirects are not followed.

## The ledger

Every captured payment becomes one journal. For INR 125.50:

| Account | Debit | Credit |
|---|---|---|
| `PROCESSOR_CLEARING:INR`, owed to us by the processor | 12550 | |
| `MERCHANT_PAYABLE:INR:<merchant>`, owed by us to the merchant | | 12550 |

A refund posts the same two lines the other way round.

- Payment Service says what happened. The ledger alone decides which accounts that touches.
- One transaction stores the journal, updates the balances and records the event. The provider
  operation's ID is unique, so an operation is posted once. The same ID with other entries is
  dead-lettered.
- An unbalanced journal is refused twice: by the `Journal` class, and by the database at commit,
  whoever wrote it. Posted journals and accounts cannot be changed, deleted or extended.
- A finance analyst corrects a mistake with a new balanced journal, an adjustment.
- Balances are a copy for fast reading. They are compared with the journals every 5 minutes, and can
  be rebuilt from them while postings go on.

The accounts are an illustration, not reviewed accounting policy. There are no fees or payouts.

## Reconciliation

The provider's settlement file lists every charge and refund that moved money in a period.
Reconciliation Service compares it with its own copy of our operations, which it builds from
`processor.operation.completed`.

```mermaid
sequenceDiagram
    participant F as Settlement files
    participant C as Reconciliation Service
    participant A as Processor Adapter
    participant P as Payment Service
    A->>C: processor.operation.completed
    F->>C: File, imported in one transaction
    C->>C: Match every row or open an exception
    opt Outcome was unknown, and an analyst confirms it
        C->>A: processor.resolution.requested
        A->>P: processor.operation.completed
        A->>C: processor.operation.completed
    end
```

Every row ends as one of these. All but the first two open an exception.

| Result | Meaning |
|---|---|
| `MATCHED` | References, kind, amount, currency and time agree |
| `REPEATED` | An earlier file had the identical row. Files may overlap. |
| `MISSING_INTERNAL` | We know no such operation |
| `AMOUNT_MISMATCH` | Another amount or currency |
| `STATUS_MISMATCH` | We believe it ended differently, or it is a refund instead of a charge |
| `REFERENCE_MISMATCH` | The provider's reference and our operation ID do not belong together |
| `DATE_MISMATCH` | It cannot have happened at that time |
| `UNRESOLVED` | We never found out the outcome, and this row answers it |
| `DUPLICATE_PROVIDER_ROW` | The same transaction again, or a reused row name with other content |
| `INVALID_ROW` | The row breaks the format |

`MISSING_PROVIDER` is the opposite case: we know of an operation that no file lists. It is reported only
once files cover all the time in which it can have happened.

- **Files:** the checksum decides whether a file is new, not its name. A file that may be incomplete, or
  whose period is not over, is rejected as a whole. The file is moved after the commit, so a crash in
  between only leads to a repeat, which the checksum reveals.
- **Order:** rows are compared again whenever our side changes, and exceptions close by themselves once
  their reason is gone. Imports and events take turns, so they cannot miss each other.
- **Resolving:** the analyst accepts what the files show. If they list the operation, it succeeded. If
  they cover its time without listing it, it never happened. The adapter refuses anything that does not
  fit the operation or contradicts a known outcome. The payment, daily limit, ledger and webhooks then
  follow the usual way.
- **Never by absence alone:** while invalid or unknown rows from the same time are open, an operation
  cannot be declared as never executed. One of those rows could be it.
- **Closing:** other differences are settled outside the platform and closed with a note. If the reason
  changes later, the exception opens again. A corrected row counts as a duplicate until the mismatch it
  corrects is closed. Then it takes its place. Every decision is kept.

Reconciliation never changes payments or the ledger itself. An analyst corrects the ledger with an
adjustment.

## Risk evaluation

One transaction counts the payment, applies the active rule set and stores the decision with its
inputs, reasons and rule version. Rules cover the amount, blocked test instruments, the merchant's
risk level, payments per merchant in 5 minutes, and repeated attempts. The most severe one decides.
Published rule sets are immutable, so a rule changes by migration, as a new version.

## Publishing events

- The relay runs inside each service. Several replicas can run it safely.
- An event waits while an earlier one with the same key is unpublished, which preserves order.
- Events carry the original request's correlation ID and trace, so logs link across services.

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
| Ledger Service is down | Payments are captured as usual. Their journals follow after the restart. |
| Notification Service is down | Payments and refunds are unaffected. Webhooks follow after the restart. |
| A merchant's endpoint is down | Its deliveries are retried for most of a day, then wait as `FAILED` for a replay. |
| Notification Service dies while sending | After 60 seconds the delivery is sent again, with the same ID. |
| Risk Service or Processor Adapter is down | Payments wait. The requests are in Kafka and are handled after the restart. |
| Payment Service is killed during a saga | After the restart it handles waiting answers and asks again for missing ones. |
| Reconciliation Service is down | Payments and refunds are unaffected. Files and events wait for the restart. |
| A settlement file is late | Operations stay `AWAITING_FILE`, and `reconciliation_awaiting_file_seconds` rises. |
| A settlement file is cut off or sent twice | A cut-off file is rejected. A repeat changes nothing. |
| The provider refuses or cannot be reached | 6 tries, then the payment is declined with `PROVIDER_UNAVAILABLE`. |
| The provider executed the charge but the answer is lost | `PROCESSING_UNKNOWN`, then the result of the lookup. |
| Processor Adapter dies during a provider call | Within 30 seconds of restarting it looks the charge up. |
| The outcome cannot be found out | After 10 lookups: `FAILED_REQUIRES_REVIEW`. A payment keeps counting towards the daily limit. A refund's amount stays set aside. Reconciliation then provides the way out. |
| The relay dies after Kafka acknowledged | Its lease expires within 60 seconds and the event is published again. Consumers discard the repeat. |
| A consumer dies after its database commit | The message is delivered again and the inbox discards it. |
| A consumer is killed | Kafka notices after 45 seconds and gives its partitions to another. |

## Known limits

- A revoked key or suspended merchant can keep working for up to 30 seconds.
- All of a merchant's payments in a day update one usage row, which caps throughput per merchant.
  Phase 8 load tests will measure that cap.
- There is no rate limiting or circuit breaker yet. During a provider outage every payment uses up its
  own tries.
- Postings in one currency take turns on the clearing account's balance row. Phase 8 load tests will
  measure that.
- The ledger check reads every journal, so its cost grows with the ledger.
- One finance analyst can post an adjustment alone. There is no second approval.
- Settlement files are read from a directory. The S3 bucket comes with Phase 7.
- Operations that ended before Phase 6 are not reconciled, because their events lack amount and times. A
  row about one is reported as `MISSING_INTERNAL`.
- An unresolved operation whose row has another amount, kind or time cannot be resolved with `resolve`.
  It needs a corrected file from the provider first.
- Events and decisions wait while a file is imported. On the development machine that took about 40
  seconds for 100,000 rows. Files over 20 MB are rejected.
- One finance analyst can resolve an outcome alone.
- A payment cancelled during review stays in the analyst's list. Deciding on it has no effect.
- Idempotency records, published outbox rows and inbox entries are never deleted yet. Inbox entries
  must outlive the longest possible replay. See ADR 0013.
- There is no tool yet for replaying dead letters.
- Refunds do not give back any of the merchant's daily limit.
- API keys have no scopes. Any valid key of a merchant can refund, manage endpoints and replay.
- An endpoint that is down for good is never switched off by itself.
- Several Notification Service replicas together can briefly exceed 2 requests per endpoint.
- Looking for due webhooks visits every active endpoint. Phase 8 load tests will measure that.
- `WEBHOOK_SECRETS_KEY` cannot be rotated yet. Changing it makes stored signing secrets unreadable.
