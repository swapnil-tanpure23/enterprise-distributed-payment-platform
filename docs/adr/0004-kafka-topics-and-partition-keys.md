# 0004. Kafka topics and partition keys

**Status:** Accepted, implemented in Phase 2

## Context

Order matters within one payment and not across payments.

## Decision

Name topics `<domain>.<commands|events>.v<major>`. Key payment topics by payment ID and operation topics by operation ID.

## Consequences

Order holds per key within one topic only, so consumers must also check aggregate versions.

## Revisit when

A single key becomes a hot partition.
