# 0013. Event retention and DLQ replay

**Status:** Proposed, for Phase 2

## Context

Replaying must not repeat business effects.

## Decision

Keep events for 7 days. Give each consumer group its own DLQ. Replay with the original event ID so deduplication still applies.

## Consequences

Inbox records must outlive the longest possible replay.

## Revisit when

Audit or analytics needs longer retention.
