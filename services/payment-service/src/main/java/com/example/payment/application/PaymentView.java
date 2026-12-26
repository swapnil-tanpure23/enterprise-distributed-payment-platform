package com.example.payment.application;

import com.example.payment.domain.model.CaptureMode;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.PaymentStatus;
import com.example.platform.kernel.CurrencyCode;
import java.time.Instant;
import java.util.UUID;

/**
 * Payment as shown to merchants. Also stored in idempotency records, so only add optional fields.
 */
public record PaymentView(
    UUID id,
    String merchantReference,
    PaymentStatus status,
    long amount,
    CurrencyCode currency,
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
        d.money().amountMinor(),
        d.money().currency(),
        d.captureMode(),
        d.description(),
        d.createdAt(),
        payment.updatedAt());
  }
}
