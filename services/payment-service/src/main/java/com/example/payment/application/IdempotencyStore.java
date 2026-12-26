package com.example.payment.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyStore {

  record Entry(
      UUID merchantId, String key, String fingerprint, int responseStatus, PaymentView response) {}

  /**
   * Claims the key, or returns false if it is taken. While another transaction holds the same key
   * uncommitted, this waits for its outcome.
   */
  boolean tryInsert(Entry entry, Instant now);

  Optional<Entry> find(UUID merchantId, String key);
}
