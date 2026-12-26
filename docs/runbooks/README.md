# Runbooks

## Payment Service returns 503 `DEPENDENCY_UNAVAILABLE`

- **Impact:** merchants whose key is not cached cannot create or read payments. Stored data is safe.
- **Check:** Merchant Service readiness at `:9081/actuator/health/readiness`, then the
  `Cannot authenticate request` warnings in the Payment Service log, which carry the cause.
- **If the cause is 401:** the two services were given different `PAYMENT_SERVICE_PASSWORD` values.
- **Recover:** restore Merchant Service. Payment Service needs no restart.
- **Afterwards:** merchants can safely retry with the same idempotency keys.

## `CONCURRENT_MODIFICATION` appears

Row locks should make this impossible. Treat it as a bug: find the correlation ID in the logs and
compare it with `payment_state_transitions`. Do not edit the payment row by hand.

## Outbox backlog grows: `outbox_oldest_age_seconds` keeps rising

- **Impact:** other services learn about payments late. Accepting payments is unaffected and no event
  is lost.
- **Check:** `not published` warnings in the Payment Service log, which give the cause and the next
  retry. Then this query in the payment database:

  ```sql
  SELECT id, topic, publish_attempts, last_error, claimed_until
  FROM outbox_events WHERE published_at IS NULL ORDER BY sequence LIMIT 20;
  ```

- **Many events waiting:** Kafka is unreachable. Restore it. Publishing resumes within a minute.
- **One payment's events waiting:** Kafka refuses its first event. `last_error` says why. If the topic
  is missing, add it to `contracts/events/topics.properties` and provision it.
- **Never** set `published_at` by hand. That loses the event.

## Messages in a `.dlq` topic: `messages_dead_lettered_total` increases

- **Impact:** that message had no effect in one consumer. The saga asks again for most lost answers, so check
  the payment's status first. An analyst's `risk.review.completed` is the exception: replay it.
- **Check:** the message headers. `x-error-category` is `INVALID_EVENT` for a contract violation by
  the producer, or `RETRIES_EXHAUSTED` for a fault in the consumer. `x-error-detail` narrows it down.
- **Fix the cause first.** Otherwise a replay fails again.
- **Replay:** there is no tool yet. Publish the unchanged value and key to the topic in
  `kafka_dlt-original-topic`. Keep the event ID, so consumers that already handled it ignore it.

## Consumer lag grows: `kafka_consumer_fetch_manager_records_lag_max`

- **Impact:** payments take longer to finish. Nothing is lost.
- **After a crash:** wait 45 seconds. Kafka reassigns partitions only once it gives up on the dead
  consumer.
- **Check:** readiness of the consumer at `/actuator/health/readiness`: Payment Service on `:9082`, Risk
  Service on `:9083`, Processor Adapter on `:9084`, Ledger Service on `:9085`. While its database is down it retries the same
  message on purpose and catches up by itself.

## Payments are stuck: `saga_stuck` is above 0

- **Impact:** these payments have asked for the same answer more than 3 times. No money is at risk.
- **Find them** in the payment database:

  ```sql
  SELECT payment_id, current_step, operation_id, requests_sent, next_request_at
  FROM payment_sagas WHERE next_request_at IS NOT NULL AND requests_sent > 3;
  ```

- **`RISK_EVALUATION`:** check Risk Service and its dead letters.
- **`LEDGER_POSTING`:** the payment is captured and only its journal is missing. Check Ledger Service
  and its dead letters.
- **`PROVIDER_OPERATION`:** look up `operation_id` as `internal_operation_id` in `provider_operations`.
  `UNKNOWN` means lookups are still running. No row means the request never arrived.
- **Recover:** fix the cause. The saga asks again within 10 minutes.
- **Never** change `operation_id`. That could charge twice.

## Payments wait for a risk analyst: `saga_awaiting_review` grows

List them with `GET /api/v1/risk/reviews` and decide with `PUT /api/v1/risk/reviews/{paymentId}`. If the
number jumped, look at the reason codes first: a new rule set may be too strict.

## An outcome could not be found out: `saga_awaiting_resolution` is above 0

- **Impact:** the customer may have been charged for a payment that is not captured.
- **Check:** ask the provider about `provider_idempotency_key` from `provider_operations`.
- **Recover:** there is no tool yet. Record the provider's answer and keep the payment as it is until
  Phase 6 adds a safe correction. Do not edit the payment, and do not send the charge again.

## The provider is failing: `provider_calls_total` with `result="NotExecuted"` or `"Ambiguous"` rises

- **Impact:** `NotExecuted` leads to declined payments after 6 tries. `Ambiguous` leads to payments in
  `PROCESSING_UNKNOWN`, and after 10 failed lookups to `FAILED_REQUIRES_REVIEW`.
- **Check:** the `next try in` warnings in the Processor Adapter log, which carry the reason.
- **Recover:** once the provider is back, waiting operations continue by themselves.

## The ledger check fails: `ledger_unbalanced_journals` or `ledger_wrong_balances` is above 0

The check runs every 5 minutes. `GET /api/v1/ledger/check` runs it at once.

- **`ledger_wrong_balances`:** stored balances differ from the journals. The journals are right.
  - **Impact:** the accounts API shows wrong amounts. No financial record is damaged.
  - **Find out why first:** nothing in the platform should cause this, so suspect a manual change.
  - **Recover:** `POST /api/v1/ledger/balances/rebuild`. Postings wait while it runs.
- **`ledger_unbalanced_journals`:** a posted journal does not balance. The database refuses these, so
  its triggers were bypassed.
  - **Impact:** the financial record itself is wrong. Stop and escalate. Do not repair rows by hand.

## A ledger command is in `ledger.commands.v1.ledger-service.posting.dlq`

- **Impact:** a captured payment has no journal. `saga_stuck` rises as well.
- **Same operation, other entries:** the log says `was already posted with other entries`. One of the
  two amounts is wrong. Compare the payment with `GET /api/v1/ledger/journals?paymentId=...`, and
  correct a wrong journal with `PUT /api/v1/ledger/adjustments/{operationId}`, using a new ID.
- **Anything else:** fix the cause. Payment Service asks again by itself, so no replay is needed.
