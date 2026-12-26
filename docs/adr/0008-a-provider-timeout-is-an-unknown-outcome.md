# 0008. A provider timeout is an unknown outcome

**Status:** Accepted, implemented

## Context

After a timeout the provider may or may not have moved money.

## Decision

Record `PROCESSING_UNKNOWN` and look the operation up by its stable reference. Never submit again blindly. Submit again only when the lookup says the provider does not know the reference, and then under the same reference, which our provider promises to execute at most once. If lookups run out, move to `FAILED_REQUIRES_REVIEW`.

## Consequences

Some payments stay unresolved longer, but none is charged twice.

## Revisit when

A provider is added that has no idempotency keys, or forgets them after some time. A lookup that finds nothing must then lead to a person, not to another submission.
