# 0010. No Redis yet

**Status:** Accepted

## Context

The blueprint suggests Redis for velocity counters and caching. Nothing needs it so far.

## Decision

Cache verified credentials in process for 30 seconds. Keep limits and velocity counts in PostgreSQL.

## Consequences

One less dependency. Each replica has its own cache, and revocation takes up to 30 seconds.

## Revisit when

Shared rate limits, or velocity checks too fast for PostgreSQL.
