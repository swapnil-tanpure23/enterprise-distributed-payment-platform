package com.example.processor.application;

import com.example.processor.domain.model.Operation;
import com.example.processor.domain.model.OperationStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable state of provider operations. */
public interface OperationStore {

  record NewOperation(
      Operation operation,
      String provider,
      String correlationId,
      String traceparent,
      UUID requestedByEvent) {}

  /**
   * An operation held by one worker.
   *
   * @param attempt tries in the current state, counted from 1
   * @param version identifies this claim
   */
  record Claimed(
      Operation operation,
      OperationStatus status,
      int attempt,
      long version,
      boolean unknownReported,
      String correlationId,
      String traceparent,
      UUID requestedByEvent) {}

  /** {@code reference} is null when the provider never gave one. */
  record Finished(
      UUID operationId,
      UUID paymentId,
      Operation.Type type,
      long amountMinor,
      String currency,
      OperationStatus status,
      String reference,
      String code,
      Instant requestedAt,
      Instant completedAt,
      long version) {}

  /** Returns false if the operation already exists. */
  boolean insert(NewOperation operation);

  /** The final result, or empty while the operation is being worked on. */
  Optional<Finished> findFinished(UUID operationId);

  /**
   * Takes due operations and saves that they are being worked on. One whose first submission was
   * never concluded, because its worker died, comes back as UNKNOWN.
   */
  List<Claimed> claim(int limit, Duration lease);

  /** Returns false, changing nothing, if the claim has passed to another worker. */
  boolean retryLater(Claimed claim, OperationStatus status, Duration delay);

  /** Returns empty, changing nothing, if the claim has passed to another worker. */
  Optional<Finished> finish(Claimed claim, OperationStatus status, String reference, String code);

  /** Replaces UNRESOLVED. Returns empty, changing nothing, if the operation is not unresolved. */
  Optional<Finished> resolve(
      UUID operationId, OperationStatus status, String reference, String code);
}
