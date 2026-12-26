# 0008. A provider timeout is an unknown outcome

**Status:** Accepted, implemented in Phase 3

## Context

After a timeout the provider may or may not have moved money.

## Decision

Record `PROCESSING_UNKNOWN` and look the operation up by its stable reference. Never submit again blindly. If lookups run out, move to `FAILED_REQUIRES_REVIEW`.

## Consequences

Some payments stay unresolved longer, but none is charged twice.

## Revisit when

The provider documents safe resubmission.
