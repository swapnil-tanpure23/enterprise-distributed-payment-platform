# 0020. A separate state for risk review

**Status:** Accepted, please confirm

## Context

The blueprint lets risk answer "review" but has no payment state for the wait. `FAILED_REQUIRES_REVIEW` also covers charges with an unknown outcome, where approving must never submit again.

## Decision

Add `PENDING_REVIEW` between `PENDING_RISK` and `PENDING_PROCESSOR`. An analyst approves or declines it, and the merchant can still cancel it.

## Consequences

Each state says exactly what a person may safely do. Merchants see one state the blueprint does not list.

## Revisit when

Reviews need a deadline or a second approver.
