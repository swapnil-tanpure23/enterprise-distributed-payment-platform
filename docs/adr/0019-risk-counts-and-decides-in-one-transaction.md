# 0019. Risk counts and decides in one transaction

**Status:** Accepted

## Context

Phase 2 counted payments from `payment.created`, separately from any decision. A burst could then be approved before it was counted.

## Decision

Risk Service counts a payment when it is asked to evaluate it, in the transaction that stores the decision. The counter's row lock makes simultaneous payments of one merchant take turns. A repeated request gets the stored decision and is not counted again.

## Consequences

The velocity rules cannot be outrun, and a decision can be explained from its stored inputs and rule version. Evaluations of one merchant do not run in parallel.

## Revisit when

One merchant needs more evaluations per second than one row lock allows. Phase 8 load tests will measure that.
