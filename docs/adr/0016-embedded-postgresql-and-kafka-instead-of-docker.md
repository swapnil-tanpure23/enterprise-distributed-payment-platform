# 0016. Embedded PostgreSQL and Kafka instead of Docker

**Status:** Accepted, please confirm

## Context

The blueprint asks for Testcontainers. The development machine has no Docker and about 7 GB of memory.

## Decision

Tests and local runs use real PostgreSQL 17 and Kafka 3.9 from Maven Central.

## Consequences

Tests exercise real locking, constraints and broker behaviour and need only a JDK. Container images themselves stay untested until Docker is available.

## Revisit when

Docker becomes available.
