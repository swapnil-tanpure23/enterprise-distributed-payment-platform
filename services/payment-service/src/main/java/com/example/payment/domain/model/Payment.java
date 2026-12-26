package com.example.payment.domain.model;

import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.policy.PaymentTransitionPolicy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Payment aggregate. Its status changes only through {@link PaymentTransitionPolicy}. */
public final class Payment {

  /** Everything fixed when the payment is accepted. */
  public record Details(
      UUID id,
      UUID merchantId,
      String merchantReference,
      Money money,
      String paymentMethodToken,
      CaptureMode captureMode,
      String description,
      Instant createdAt) {

    /** Leaves out the token, which must not reach logs. */
    @Override
    public String toString() {
      return "Payment[" + id + "]";
    }
  }

  private final Details details;
  private final long version;
  private final List<StateTransition> newTransitions = new ArrayList<>();
  private PaymentStatus status;
  private Instant updatedAt;
  private int transitionCount;

  private Payment(
      Details details, PaymentStatus status, long version, int transitionCount, Instant updatedAt) {
    this.details = details;
    this.status = status;
    this.version = version;
    this.transitionCount = transitionCount;
    this.updatedAt = updatedAt;
  }

  /** Accepts a request that has passed validation and is ready for risk evaluation. */
  public static Payment accept(Details details) {
    Instant now = details.createdAt();
    Payment payment = new Payment(details, PaymentStatus.CREATED, 0, 0, now);
    payment.record(null, PaymentStatus.CREATED, null, now);
    payment.transitionTo(PaymentStatus.VALIDATING, null, now);
    payment.transitionTo(PaymentStatus.PENDING_RISK, null, now);
    return payment;
  }

  /** Rebuilds a stored payment. */
  public static Payment restore(
      Details details, PaymentStatus status, long version, int transitionCount, Instant updatedAt) {
    return new Payment(details, status, version, transitionCount, updatedAt);
  }

  public void cancel(Instant now) {
    transitionTo(PaymentStatus.CANCELLED, "MERCHANT_REQUEST", now);
  }

  private void transitionTo(PaymentStatus next, String reasonCode, Instant now) {
    if (!PaymentTransitionPolicy.allows(status, next)) {
      throw new PaymentException(
          PaymentException.Reason.INVALID_STATE_TRANSITION,
          "A payment in state " + status + " cannot move to " + next + ".");
    }
    PaymentStatus previous = status;
    status = next;
    updatedAt = now;
    record(previous, next, reasonCode, now);
  }

  private void record(PaymentStatus from, PaymentStatus to, String reasonCode, Instant now) {
    newTransitions.add(new StateTransition(++transitionCount, from, to, reasonCode, now));
  }

  public Details details() {
    return details;
  }

  public UUID id() {
    return details.id();
  }

  public PaymentStatus status() {
    return status;
  }

  /** The version this instance was loaded at, for optimistic locking. */
  public long version() {
    return version;
  }

  public Instant updatedAt() {
    return updatedAt;
  }

  /** Transitions made since this instance was created or loaded. */
  public List<StateTransition> newTransitions() {
    return List.copyOf(newTransitions);
  }
}
