# 0021. Refunds are separate from the payment

**Status:** Accepted, please confirm

## Context

The blueprint lists `PARTIALLY_REFUNDED` and `REFUNDED` as payment states in section 3.1, but section 3.2 says a refund must not overwrite the payment's status. It also allows refunds to start inside Payment Service instead of a service of their own.

## Decision

Keep a refunded payment `CAPTURED` and show its refunded and pending amounts. Each refund is a record with its own states, in the Payment Service database. The limit is checked and the amount set aside under the payment's row lock. Refunds use the processor and ledger topics that charges use, with a type in the message, instead of separate `refund.commands` topics.

## Consequences

The limit holds in one transaction, without coordination between services. A failed refund never leaves the payment in a misleading state. Clients must look at the amounts to see that a payment was refunded. Refunds and charges share the adapter's capacity.

## Revisit when

Refunds need their own team, scaling or approval process.
