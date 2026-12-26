# 0006. Polling outbox before CDC

**Status:** Accepted

## Context

Writing to the database and Kafka separately can lose or invent events. The blueprint asks the relay to hold row locks until Kafka acknowledges (5.4), but also forbids open transactions while waiting for Kafka (4.3).

## Decision

Store events in an outbox table in the same transaction. A relay leases rows for 60 seconds in one short statement using `FOR UPDATE SKIP LOCKED`, publishes them, and marks them after the broker acknowledges. No transaction is open while it waits. An event is not leased while an earlier one with the same key is unpublished.

## Consequences

Events can be published twice, so every consumer deduplicates. Polling adds up to half a second. Each payment has one event in flight at a time.

## Revisit when

Polling load or latency becomes a problem. Then consider Debezium.
