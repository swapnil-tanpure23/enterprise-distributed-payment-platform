# 0009. Immutable ledger with a rebuildable balance

**Status:** Accepted, implemented in Phase 4

## Context

Financial history must be auditable.

## Decision

Never update or delete posted journal lines. Correct with reversing entries. Treat balances as a projection.

## Consequences

Balances can always be recomputed. Storage only grows.

## Revisit when

Rebuilding becomes too slow without snapshots.
