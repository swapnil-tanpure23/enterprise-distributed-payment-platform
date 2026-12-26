# 0016. Embedded PostgreSQL instead of Docker

**Status:** Accepted, please confirm

## Context

The blueprint asks for Testcontainers. The development machine has no Docker and about 7 GB of memory.

## Decision

Tests and local runs use real PostgreSQL 17 binaries from Maven Central. Phase 2 can run Kafka the same way.

## Consequences

Tests exercise real locking and constraints and need only a JDK. Container images themselves stay untested until Docker is available.

## Revisit when

Docker becomes available.
