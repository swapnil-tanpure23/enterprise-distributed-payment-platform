package com.example.reconciliation.domain.model;

import com.example.platform.kernel.CurrencyCode;
import java.time.Instant;

/**
 * One movement of money, as the provider reports it.
 *
 * @param rowReference the provider's name for the row
 * @param ourReference the operation ID that we sent; null if the provider did not state one
 */
public record SettlementRow(
    String rowReference,
    String providerReference,
    String ourReference,
    Status status,
    long amountMinor,
    CurrencyCode currency,
    Instant occurredAt) {

  public enum Status {
    CAPTURED,
    REFUNDED
  }
}
