package com.example.risk.domain.model;

import java.time.Instant;
import java.util.UUID;

/** The facts about a payment that risk rules look at. */
public record PaymentToAssess(
    UUID paymentId,
    UUID merchantId,
    long amountMinor,
    String currency,
    String paymentMethodToken,
    Instant requestedAt) {

  /** Leaves out the token, which must not reach logs. */
  @Override
  public String toString() {
    return "PaymentToAssess[" + paymentId + "]";
  }
}
