package com.example.payment.domain.exception;

/** A request that a payment business rule does not allow. */
public class PaymentException extends RuntimeException {

  public enum Reason {
    PAYMENT_NOT_FOUND,
    REFUND_NOT_FOUND,
    INVALID_STATE_TRANSITION,
    IDEMPOTENCY_KEY_REUSED,
    DUPLICATE_MERCHANT_REFERENCE,
    MERCHANT_SUSPENDED,
    CURRENCY_NOT_SUPPORTED,
    TRANSACTION_LIMIT_EXCEEDED,
    DAILY_LIMIT_EXCEEDED,
    AMOUNT_EXCEEDS_REFUNDABLE,
    CONCURRENT_MODIFICATION
  }

  private final Reason reason;

  public PaymentException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
