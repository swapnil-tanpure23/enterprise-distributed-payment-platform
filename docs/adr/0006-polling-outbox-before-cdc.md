# 0006. Polling outbox before CDC

**Status:** Accepted, implemented in Phase 2

## Context

Writing to the database and Kafka separately can lose or invent events.

## Decision

Store events in an outbox table in the same transaction. A relay polls with `FOR UPDATE SKIP LOCKED` and marks rows after the broker acknowledges.

## Consequences

Events can be published twice, so every consumer deduplicates. Polling adds a little latency.

## Revisit when

Polling load or latency becomes a problem. Then consider Debezium.
