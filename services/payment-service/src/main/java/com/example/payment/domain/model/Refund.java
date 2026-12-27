package com.example.payment.domain.model;

import com.example.payment.domain.exception.PaymentException;
import java.time.Instant;
import java.util.UUID;

/**
 * Gives back part or all of a captured payment. Change it only while holding the payment's row
 * lock, together with the totals on the payment.
 */
public final class Refund {

  /**
   * Everything fixed when the refund is requested.
   *
   * @param id also identifies the one provider operation and the one journal of this refund
   * @param requestedBy the public prefix of the API key used
   */
  public record Details(
      UUID id,
      UUID paymentId,
      UUID merchantId,
      Money money,
      RefundReason reason,
      String requestedBy,
      Instant createdAt) {}

  private final Details details;
  private RefundStatus status;
  private String failureCode;
  private String providerReference;
  private Instant updatedAt;

  private Refund(
      Details details,
      RefundStatus status,
      String failureCode,
      String providerReference,
      Instant updatedAt) {
    this.details = details;
    this.status = status;
    this.failureCode = failureCode;
    this.providerReference = providerReference;
    this.updatedAt = updatedAt;
  }

  public static Refund request(Details details) {
    return new Refund(details, RefundStatus.PENDING_PROCESSOR, null, null, details.createdAt());
  }

  /** Rebuilds a stored refund. */
  public static Refund restore(
      Details details,
      RefundStatus status,
      String failureCode,
      String providerReference,
      Instant updatedAt) {
    return new Refund(details, status, failureCode, providerReference, updatedAt);
  }

  public void providerOutcomeUnknown(Instant now) {
    become(RefundStatus.PROCESSING_UNKNOWN, now);
  }

  public void succeed(String reference, Instant now) {
    become(RefundStatus.SUCCEEDED, now);
    providerReference = reference;
  }

  public void decline(String reference, String code, Instant now) {
    become(RefundStatus.DECLINED, now);
    providerReference = reference;
    failureCode = code;
  }

  public void requireManualReview(Instant now) {
    become(RefundStatus.FAILED_REQUIRES_REVIEW, now);
  }

  private void become(RefundStatus next, Instant now) {
    if (!status.canBecome(next)) {
      throw new PaymentException(
          PaymentException.Reason.INVALID_STATE_TRANSITION,
          "A refund in state " + status + " cannot move to " + next + ".");
    }
    status = next;
    updatedAt = now;
  }

  public Details details() {
    return details;
  }

  public UUID id() {
    return details.id();
  }

  public RefundStatus status() {
    return status;
  }

  /** Why the refund was declined, or null. */
  public String failureCode() {
    return failureCode;
  }

  /** Null until the provider has answered. */
  public String providerReference() {
    return providerReference;
  }

  public Instant updatedAt() {
    return updatedAt;
  }
}
