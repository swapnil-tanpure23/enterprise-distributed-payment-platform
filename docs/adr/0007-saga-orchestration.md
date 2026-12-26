# 0007. Saga orchestration

**Status:** Accepted, implemented in Phase 3

## Context

Payments need timeouts, recovery and one place to see progress.

## Decision

Payment Service orchestrates and stores each step in its database.

## Consequences

The flow is visible and can resume after a restart. Payment Service knows every participant.

## Revisit when

Orchestration logic outgrows Payment Service.
