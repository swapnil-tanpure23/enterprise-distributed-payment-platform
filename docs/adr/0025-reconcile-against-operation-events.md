# 0025. Reconcile against operation events

**Status:** Accepted

## Context

Reconciliation needs our side of the records. The adapter knows what was asked of the provider, and other services must not read its database.

## Decision

Extend `processor.operation.completed` with amount, currency and times, and let Reconciliation Service keep its own copy. Compare whenever either side changes. Report an operation as missing only once the periods of the files cover all the time in which it can have happened.

## Consequences

The order of arrival does not matter, and late events close their exceptions. Operations from before Phase 6 are not compared. Imports, events and decisions take turns on one lock, so a large file delays the others.

## Revisit when

Files take minutes to import, or a second provider is added.
