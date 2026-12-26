package com.example.merchant.domain.model;

import com.example.platform.kernel.CurrencyCode;
import java.time.Instant;
import java.util.UUID;

public record Merchant(
    UUID id,
    String externalReference,
    String legalName,
    String displayName,
    MerchantStatus status,
    CurrencyCode currency,
    MerchantLimits limits,
    Instant createdAt,
    Instant updatedAt) {

  public Merchant withStatus(MerchantStatus newStatus, Instant now) {
    return new Merchant(
        id, externalReference, legalName, displayName, newStatus, currency, limits, createdAt, now);
  }

  public Merchant withLimits(MerchantLimits newLimits, Instant now) {
    return new Merchant(
        id, externalReference, legalName, displayName, status, currency, newLimits, createdAt, now);
  }
}
