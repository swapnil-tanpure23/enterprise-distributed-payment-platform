# 0005. JSON Schema for contracts

**Status:** Accepted

## Context

Contracts must be checked automatically. A registry is one more thing to run.

## Decision

Use OpenAPI 3.1 for HTTP and JSON Schema files for events, both in `contracts/` and checked by tests.

## Consequences

Easy to read and review. Larger messages than Avro, and compatibility rules are ours to test.

## Revisit when

Message size or many independent consumers justify Avro and a registry.
