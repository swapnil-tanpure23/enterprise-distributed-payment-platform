package com.example.payment.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable progress of each payment. Change it only while holding the payment's row lock. */
public interface SagaStore {

  enum Step {
    RISK_EVALUATION,
    /** A risk analyst decides next. */
    RISK_REVIEW,
    PROVIDER_OPERATION,
    /** Captured. The ledger still has to record it. */
    LEDGER_POSTING,
    /** The provider's outcome could not be found out, and a person must. */
    MANUAL_RESOLUTION,
    DONE
  }

  /**
   * {@code operationId} is null before the provider step. {@code nextRequestAt} is null while no
   * answer is expected.
   */
  record Saga(
      UUID paymentId, Step step, UUID operationId, int requestsSent, Instant nextRequestAt) {}

  void insert(Saga saga, Instant now);

  void update(Saga saga, Instant now);

  Optional<Saga> find(UUID paymentId);

  /** Payments whose answer is overdue, longest first. */
  List<UUID> overdue(Instant now, int limit);
}
