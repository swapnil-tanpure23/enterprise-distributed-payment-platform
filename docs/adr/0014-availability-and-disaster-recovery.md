# 0014. Availability and disaster recovery

**Status:** Proposed, for Phase 7

## Context

Multi-AZ everything is costly for a learning system.

## Decision

Spread subnets over two zones, but run the database in one zone with point-in-time recovery. Test a restore in Phase 8.

## Consequences

A zone outage means downtime. RPO is minutes, and RTO is the time a restore takes.

## Revisit when

The budget allows Multi-AZ.
