package com.example.reconciliation.application;

import com.example.reconciliation.domain.model.MatchStatus;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.SettlementRow;
import com.example.reconciliation.domain.policy.MatchingPolicy.Earlier;
import com.example.reconciliation.domain.policy.SettlementReader.Line;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The provider's rows, our operations, and what comparing them has shown. */
public interface Settlements {

  record NewFile(
      UUID id, String name, String checksum, Instant from, Instant to, Instant receivedAt) {}

  /** {@code checksum} is null if the file was too large to read. */
  record RejectedFile(UUID id, String name, String checksum, String reason, Instant receivedAt) {}

  /** A valid row with all that is needed to judge it. {@code operation} may be null. */
  record Candidate(long rowId, int line, SettlementRow row, Operation operation, Earlier earlier) {}

  record Judged(long rowId, MatchStatus status, UUID operationId) {}

  /**
   * Makes everything that compares or decides take turns until the transaction ends. Otherwise a
   * row and its operation, stored at the same moment, could miss each other.
   */
  void lock();

  Optional<UUID> importedAs(String checksum);

  boolean isImported(UUID fileId);

  void insertFile(NewFile file);

  void insertRejected(RejectedFile file);

  /** Valid rows start as NEW and must be judged in the same transaction. */
  void insertRows(UUID fileId, List<Line> lines);

  /** Counts the rows. Fails if one has not been judged. */
  void completeFile(UUID fileId);

  /** Valid rows of a file in order, after the given line. */
  List<Candidate> candidates(UUID fileId, int afterLine, int limit);

  /** Valid rows that name the operation by either reference. */
  List<Candidate> candidates(Operation operation);

  /** Saves the judgements, and opens and closes exceptions accordingly. */
  void save(List<Judged> judged);

  /**
   * Stores the operation, or the outcome of one that was unresolved. Returns false if this says
   * nothing new, and fails if it contradicts what is known.
   */
  boolean store(Operation operation);

  /**
   * Finds out where our operations stand, and opens and closes exceptions for those the provider
   * does not list.
   *
   * @param operationId only this operation; null for those of the file and all that await one
   */
  void updateOperations(UUID operationId, UUID fileId, Duration tolerance);

  /**
   * Whether files from the time of the operation have rows that nobody has explained yet. One of
   * them could be about this operation.
   */
  boolean hasUnexplainedRows(Operation operation, Duration tolerance);
}
