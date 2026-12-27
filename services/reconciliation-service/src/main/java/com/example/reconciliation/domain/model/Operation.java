package com.example.reconciliation.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * What we believe the provider did.
 *
 * @param providerReference null when the provider never gave one
 * @param requestedAt the provider cannot have executed it earlier
 * @param completedAt when we recorded the outcome
 */
public record Operation(
    UUID id,
    UUID paymentId,
    Type type,
    Outcome outcome,
    String providerReference,
    long amountMinor,
    String currency,
    Instant requestedAt,
    Instant completedAt) {

  public enum Type {
    CHARGE,
    REFUND
  }

  public enum Outcome {
    CAPTURED,
    REFUNDED,
    DECLINED,
    /** The provider certainly did not execute it. */
    FAILED,
    /** Nobody knows whether the provider executed it. */
    UNRESOLVED
  }

  /** The outcome of an operation of this type that moved money. */
  public Outcome success() {
    return type == Type.CHARGE ? Outcome.CAPTURED : Outcome.REFUNDED;
  }
}
