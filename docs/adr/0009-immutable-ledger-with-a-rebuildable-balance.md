# 0009. Immutable ledger with a rebuildable balance

**Status:** Accepted

## Context

Financial history must be auditable.

## Decision

Never update or delete posted journal lines. Correct with reversing entries. Treat balances as a projection, updated in the transaction that posts. The database enforces balance and immutability itself, as well as the application. Payment Service asks for a posting and waits for the confirmation without holding up the payment.

## Consequences

Balances can always be recomputed. Storage only grows. Postings in one currency take turns, because all of them update the clearing account's balance. A captured payment can briefly have no journal.

## Revisit when

Rebuilding becomes too slow without snapshots, or the clearing account's row limits throughput.
