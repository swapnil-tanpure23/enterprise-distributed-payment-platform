# 0003. One database and owner per service

**Status:** Accepted

## Context

Shared tables would couple services invisibly.

## Decision

Each service has its own PostgreSQL database and role on a shared server. Services exchange data only through APIs and events.

## Consequences

No cross-service joins or transactions, so workflows need a saga and an outbox.

## Revisit when

One service needs its own server for load or isolation.
