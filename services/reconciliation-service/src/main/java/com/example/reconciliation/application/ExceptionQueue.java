package com.example.reconciliation.application;

import com.example.reconciliation.domain.model.MatchStatus;
import com.example.reconciliation.domain.model.Operation;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Differences that a person has to look at, and the figures around them. */
public interface ExceptionQueue {

  enum Status {
    OPEN,
    /** An analyst has decided, and the Processor Adapter has not answered yet. */
    RESOLVING,
    CLOSED
  }

  /** The provider's row. All but the first two are null if the row is invalid. */
  record Row(
      UUID fileId,
      int line,
      String rowReference,
      String providerReference,
      String ourReference,
      String status,
      Long amountMinor,
      String currency,
      Instant occurredAt) {}

  /**
   * @param reason why the row is invalid, else null
   * @param operation null if we know of none
   * @param row null if the provider lists none
   */
  record Entry(
      long id,
      MatchStatus category,
      String reason,
      Status status,
      Instant openedAt,
      Instant closedAt,
      String decidedBy,
      String note,
      Operation operation,
      Row row) {

    /**
     * Whether the settlement files show what became of an operation whose outcome is unknown. If
     * so, the exception must not simply be closed.
     */
    public boolean resolvable() {
      return operation != null
          && operation.outcome() == Operation.Outcome.UNRESOLVED
          && (category == MatchStatus.UNRESOLVED || category == MatchStatus.MISSING_PROVIDER);
    }
  }

  record Filter(Status status, MatchStatus category, Long after) {}

  /** {@code rejection} and the period are null for imported and for rejected files respectively. */
  record File(
      UUID id,
      String name,
      String status,
      String rejection,
      Instant from,
      Instant to,
      int rows,
      Instant receivedAt) {}

  record Count(String name, long count) {}

  record Total(String currency, long capturedMinor, long refundedMinor) {}

  /** {@code totals} leaves out rows that are repeated, duplicate or invalid. */
  record Report(File file, List<Count> rows, List<Total> totals) {}

  /** {@code oldestAwaitingFile} is null if none waits. */
  record Summary(List<Count> operations, List<Count> openExceptions, Instant oldestAwaitingFile) {}

  Optional<Entry> find(long id);

  /** Oldest first. */
  List<Entry> list(Filter filter, int limit);

  void decide(long id, Status status, String decision, String analyst, String note, Instant now);

  /** Newest first. */
  List<File> files(UUID before, int limit);

  Optional<Report> report(UUID fileId);

  Summary summary();
}
