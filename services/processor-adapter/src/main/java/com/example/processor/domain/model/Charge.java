package com.example.processor.domain.model;

import java.util.UUID;

/** One charge to execute at most once, however often it is requested. */
public record Charge(
    UUID operationId,
    UUID paymentId,
    long amountMinor,
    String currency,
    String paymentMethodToken) {

  /** The same for every attempt, so that the provider can recognise a repeat. */
  public String idempotencyKey() {
    return operationId.toString();
  }

  /** Leaves out the token, which must not reach logs. */
  @Override
  public String toString() {
    return "Charge[" + operationId + "]";
  }
}
