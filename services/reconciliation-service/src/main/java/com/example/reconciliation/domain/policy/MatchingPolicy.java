package com.example.reconciliation.domain.policy;

import com.example.reconciliation.domain.model.MatchStatus;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.Operation.Outcome;
import com.example.reconciliation.domain.model.SettlementRow;
import java.time.Duration;
import java.time.Instant;

/** Compares one row of the provider with our record of the operation. */
public final class MatchingPolicy {

  /** Whether rows imported before this one were about the same thing. */
  public enum Earlier {
    NONE,
    /** Another file had the identical row. */
    IDENTICAL,
    /** One had the same row reference or provider reference. */
    SIMILAR
  }

  private MatchingPolicy() {}

  /**
   * @param operation found by either reference; null if there is none
   * @param tolerance how far the two clocks may differ
   */
  public static MatchStatus classify(
      SettlementRow row, Operation operation, Earlier earlier, Duration tolerance) {
    if (earlier != Earlier.NONE) {
      return earlier == Earlier.IDENTICAL
          ? MatchStatus.REPEATED
          : MatchStatus.DUPLICATE_PROVIDER_ROW;
    }
    if (operation == null) {
      return MatchStatus.MISSING_INTERNAL;
    }
    if (!sameReferences(row, operation)) {
      return MatchStatus.REFERENCE_MISMATCH;
    }
    if (!operation.success().name().equals(row.status().name())) {
      return MatchStatus.STATUS_MISMATCH;
    }
    if (row.amountMinor() != operation.amountMinor()
        || !row.currency().name().equals(operation.currency())) {
      return MatchStatus.AMOUNT_MISMATCH;
    }
    if (!isPossible(row.occurredAt(), operation, tolerance)) {
      return MatchStatus.DATE_MISMATCH;
    }
    if (operation.outcome() == Outcome.UNRESOLVED) {
      return MatchStatus.UNRESOLVED;
    }
    return operation.outcome() == operation.success()
        ? MatchStatus.MATCHED
        : MatchStatus.STATUS_MISMATCH;
  }

  private static boolean sameReferences(SettlementRow row, Operation operation) {
    boolean ours =
        row.ourReference() == null
            || row.ourReference().equalsIgnoreCase(operation.id().toString());
    boolean theirs =
        operation.providerReference() == null
            || operation.providerReference().equals(row.providerReference());
    return ours && theirs;
  }

  private static boolean isPossible(Instant at, Operation operation, Duration tolerance) {
    return !at.isBefore(operation.requestedAt().minus(tolerance))
        && !at.isAfter(operation.completedAt().plus(tolerance));
  }
}
