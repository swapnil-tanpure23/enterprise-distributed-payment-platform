package com.example.processor.domain.model;

import java.util.UUID;

/**
 * One thing to have the provider do at most once, however often it is requested.
 *
 * @param paymentMethodToken what to charge; null for a refund
 * @param chargeReference the provider's reference of the charge to refund; null for a charge
 */
public record Operation(
    UUID operationId,
    UUID paymentId,
    Type operationType,
    long amountMinor,
    String currency,
    String paymentMethodToken,
    String chargeReference) {

  public enum Type {
    CHARGE,
    REFUND
  }

  /** The same for every attempt, so that the provider can recognise a repeat. */
  public String idempotencyKey() {
    return operationId.toString();
  }

  /** Leaves out the token, which must not reach logs. */
  @Override
  public String toString() {
    return "Operation[" + operationId + "]";
  }
}
