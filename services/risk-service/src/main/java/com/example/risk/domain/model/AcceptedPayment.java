package com.example.risk.domain.model;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** What velocity rules need to know about a payment. */
public record AcceptedPayment(
    UUID merchantId, long amountMinor, String currency, Instant acceptedAt) {

  /**
   * The minute this payment counts towards. It uses the payment's own time, so late or replayed
   * events land in the right bucket.
   */
  public Instant bucketStart() {
    return acceptedAt.truncatedTo(ChronoUnit.MINUTES);
  }
}
