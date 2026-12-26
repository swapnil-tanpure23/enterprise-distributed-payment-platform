# 0017. JdbcClient instead of JPA

**Status:** Accepted

## Context

Correctness here rests on `ON CONFLICT`, row locks and conditional updates.

## Decision

Use explicit SQL through Spring `JdbcClient`, behind repository ports.

## Consequences

The SQL that protects each invariant is visible. Mapping is written by hand.

## Revisit when

A service with a large and mostly plain CRUD model.
