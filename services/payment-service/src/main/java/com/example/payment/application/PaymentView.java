package com.example.payment.application;

import com.example.payment.domain.model.CaptureMode;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.PaymentStatus;
import com.example.platform.kernel.CurrencyCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/**
 * Payment as shown to merchants. Also stored in idempotency records, so only add optional fields.
 * Absent fields are left out, so that an older instance can still read what a newer one stored.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentView(
    UUID id,
    String merchantReference,
    PaymentStatus status,
    String failureCode,
    long amount,
    CurrencyCode currency,
    Long refundedAmount,
    Long pendingRefundAmount,
    CaptureMode captureMode,
    String description,
    Instant createdAt,
    Instant updatedAt) {

  static PaymentView of(Payment payment) {
    var d = payment.details();
    return new PaymentView(
        d.id(),
        d.merchantReference(),
        payment.status(),
        payment.failureCode(),
        d.money().amountMinor(),
        d.money().currency(),
        unlessZero(payment.refunded()),
        unlessZero(payment.refundPending()),
        d.captureMode(),
        d.description(),
        d.createdAt(),
        payment.updatedAt());
  }

  private static Long unlessZero(long amount) {
    return amount == 0 ? null : amount;
  }
}
