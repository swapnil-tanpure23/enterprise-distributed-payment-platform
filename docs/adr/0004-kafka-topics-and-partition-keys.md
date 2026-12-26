# 0004. Kafka topics and partition keys

**Status:** Accepted

## Context

Order matters within one payment and not across payments.

## Decision

Name topics `<domain>.<commands|events>.v<major>`. Key payment topics by payment ID and operation topics by operation ID. Dead-letter topics are `<source topic>.<consumer group>.dlq`. Topics are provisioned from `contracts/events/topics.properties`, never created by services.

## Consequences

Order holds per key within one topic only, so consumers must also check aggregate versions. A new topic must be added to the list before its producer is deployed.

## Revisit when

A single key becomes a hot partition.
