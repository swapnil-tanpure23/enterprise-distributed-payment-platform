package com.example.payment.application;

import com.example.payment.domain.model.Refund;
import com.example.payment.domain.model.RefundReason;
import com.example.payment.domain.model.RefundStatus;
import com.example.platform.kernel.CurrencyCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/** Refund as shown to merchants. Stored in idempotency records too, like {@link PaymentView}. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RefundView(
    UUID id,
    UUID paymentId,
    RefundStatus status,
    String failureCode,
    long amount,
    CurrencyCode currency,
    RefundReason reason,
    Instant createdAt,
    Instant updatedAt) {

  static RefundView of(Refund refund) {
    var d = refund.details();
    return new RefundView(
        d.id(),
        d.paymentId(),
        refund.status(),
        refund.failureCode(),
        d.money().amountMinor(),
        d.money().currency(),
        d.reason(),
        d.createdAt(),
        refund.updatedAt());
  }
}
