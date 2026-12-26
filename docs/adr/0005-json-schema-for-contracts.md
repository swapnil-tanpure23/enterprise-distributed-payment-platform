# 0005. JSON Schema for contracts

**Status:** Accepted

## Context

Contracts must be checked automatically. A registry is one more thing to run.

## Decision

Use OpenAPI 3.1 for HTTP and JSON Schema files for events, both in `contracts/`. Tests check HTTP bodies. Events are validated at run time by producer and consumer. Unknown fields are allowed, so optional fields can be added within a version; anything else needs a new version.

## Consequences

Easy to read and review. Larger messages than Avro, and compatibility rules are ours to test.

## Revisit when

Message size or many independent consumers justify Avro and a registry.
