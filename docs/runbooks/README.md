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

- **Impact:** that event had no effect in one consumer. Risk Service undercounts velocity.
- **Check:** the message headers. `x-error-category` is `INVALID_EVENT` for a contract violation by
  the producer, or `RETRIES_EXHAUSTED` for a fault in the consumer. `x-error-detail` narrows it down.
- **Fix the cause first.** Otherwise a replay fails again.
- **Replay:** there is no tool yet. Publish the unchanged value and key to the topic in
  `kafka_dlt-original-topic`. Keep the event ID, so consumers that already handled it ignore it.

## Consumer lag grows: `kafka_consumer_fetch_manager_records_lag_max`

- **Impact:** decisions use old data. Nothing is lost.
- **After a crash:** wait 45 seconds. Kafka reassigns partitions only once it gives up on the dead
  consumer.
- **Check:** Risk Service readiness at `:9083/actuator/health/readiness`. While its database is down
  it retries the same message on purpose and catches up by itself.
