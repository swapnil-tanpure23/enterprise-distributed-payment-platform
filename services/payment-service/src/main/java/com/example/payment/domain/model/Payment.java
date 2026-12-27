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
  private String providerReference;
  private String failureCode;
  private int transitionCount;
  private long refunded;
  private long refundPending;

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
      Details details,
      PaymentStatus status,
      String providerReference,
      String failureCode,
      long version,
      int transitionCount,
      long refunded,
      long refundPending,
      Instant updatedAt) {
    Payment payment = new Payment(details, status, version, transitionCount, updatedAt);
    payment.providerReference = providerReference;
    payment.failureCode = failureCode;
    payment.refunded = refunded;
    payment.refundPending = refundPending;
    return payment;
  }

  public void cancel(Instant now) {
    transitionTo(PaymentStatus.CANCELLED, "MERCHANT_REQUEST", now);
  }

  public void holdForReview(Instant now) {
    transitionTo(PaymentStatus.PENDING_REVIEW, "RISK_REVIEW", now);
  }

  /** Crosses the provider boundary: from here on money may move. */
  public void approveRisk(Instant now) {
    transitionTo(PaymentStatus.PENDING_PROCESSOR, "RISK_APPROVED", now);
  }

  /** The code is all that merchants learn. The rules that fired stay in Risk Service. */
  public void declineByRisk(Instant now) {
    transitionTo(PaymentStatus.DECLINED, "RISK_DECLINED", now);
    failureCode = "RISK_DECLINED";
  }

  public void providerOutcomeUnknown(Instant now) {
    transitionTo(PaymentStatus.PROCESSING_UNKNOWN, "NO_PROVIDER_ANSWER", now);
  }

  public void capture(String reference, Instant now) {
    transitionTo(PaymentStatus.CAPTURED, "PROVIDER_CAPTURED", now);
    providerReference = reference;
  }

  public void declineByProvider(String reference, String code, Instant now) {
    transitionTo(PaymentStatus.DECLINED, code, now);
    providerReference = reference;
    failureCode = code;
  }

  /** Nobody could find out whether the provider charged. Only an unknown outcome ends here. */
  public void requireManualReview(Instant now) {
    if (status == PaymentStatus.PENDING_PROCESSOR) {
      providerOutcomeUnknown(now);
    }
    transitionTo(PaymentStatus.FAILED_REQUIRES_REVIEW, "OUTCOME_UNRESOLVED", now);
  }

  /**
   * Sets part of the captured amount aside for a refund. Refunds still under way count in full, so
   * that all of them together can never exceed what was captured.
   */
  public void reserveRefund(long amountMinor, Instant now) {
    if (status != PaymentStatus.CAPTURED) {
      throw new PaymentException(
          PaymentException.Reason.INVALID_STATE_TRANSITION,
          "Only a captured payment can be refunded. This one is " + status + ".");
    }
    long refundable = details.money().amountMinor() - refunded - refundPending;
    if (amountMinor > refundable) {
      throw new PaymentException(
          PaymentException.Reason.AMOUNT_EXCEEDS_REFUNDABLE,
          "At most " + refundable + " of this payment can still be refunded.");
    }
    refundPending += amountMinor;
    updatedAt = now;
  }

  public void refundSucceeded(long amountMinor, Instant now) {
    refundPending -= amountMinor;
    refunded += amountMinor;
    updatedAt = now;
  }

  /** The money stayed where it was and can be refunded again. */
  public void refundFailed(long amountMinor, Instant now) {
    refundPending -= amountMinor;
    updatedAt = now;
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

  /** Null until the provider has answered. */
  public String providerReference() {
    return providerReference;
  }

  /** Why the payment was declined, or null. */
  public String failureCode() {
    return failureCode;
  }

  /** What the merchant's customer has got back. */
  public long refunded() {
    return refunded;
  }

  /** Set aside for refunds that have no final outcome yet. */
  public long refundPending() {
    return refundPending;
  }

  /** Transitions made since this instance was created or loaded. */
  public List<StateTransition> newTransitions() {
    return List.copyOf(newTransitions);
  }
}
