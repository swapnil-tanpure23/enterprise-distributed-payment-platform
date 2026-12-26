# 0007. Saga orchestration

**Status:** Accepted, implemented

## Context

Payments need timeouts, recovery and one place to see progress.

## Decision

Payment Service orchestrates and stores each step in its database, one `payment_sagas` row per payment. If an answer is overdue it sends the same request again. Receivers recognise a repeat by its payment or operation ID and send their stored answer again.

## Consequences

The flow is visible and can resume after a restart. Payment Service knows every participant. Any lost message heals by itself, except an analyst's decision: no timer runs during a review, so a dead-lettered `risk.review.completed` must be replayed.

## Revisit when

Orchestration logic outgrows Payment Service.
