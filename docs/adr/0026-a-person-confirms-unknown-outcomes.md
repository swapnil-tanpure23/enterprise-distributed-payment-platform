# 0026. A person confirms unknown outcomes

**Status:** Accepted, please confirm

## Context

A settlement file can show what became of a payment or refund in `FAILED_REQUIRES_REVIEW`. Acting on a wrong file would move money in the books, or free money that is gone.

## Decision

Files never change an outcome by themselves. A finance analyst confirms each one. Reconciliation Service then sends a command, and the Processor Adapter, which owns the operation, checks and records it. Concluding that something never happened is blocked while unexplained rows remain.

## Consequences

Every such change has a name and a note. It takes work for each unknown outcome, which should be rare. Payment, ledger and webhooks need no special path.

## Revisit when

Unknown outcomes become frequent, or files are signed.
