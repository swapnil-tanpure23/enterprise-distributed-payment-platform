# 0012. Rolling ECS deployment before blue/green

**Status:** Proposed, for Phase 7

## Context

Both work on ECS. Blue/green needs a second target group and more setup.

## Decision

Start with rolling deployments, the circuit breaker and automatic rollback.

## Consequences

Old and new versions run together, so schema changes must be backward compatible.

## Revisit when

A release needs instant rollback or pre-traffic tests.
