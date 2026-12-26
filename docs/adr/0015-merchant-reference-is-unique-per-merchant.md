# 0015. Merchant reference is unique per merchant

**Status:** Accepted, please confirm

## Context

The blueprint asks for a decision and defaults to unique unless the product allows reuse.

## Decision

Enforce `UNIQUE (merchant_id, merchant_reference)`.

## Consequences

Protects against paying an order twice under two idempotency keys. After a decline or cancellation, a new attempt needs a new reference such as `ORDER-91-2`.

## Revisit when

Merchants need to retry under the same reference.
