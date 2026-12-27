package com.example.payment.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyStore {

  record Entry(
      UUID merchantId,
      String key,
      String fingerprint,
      UUID resourceId,
      int responseStatus,
      Object response) {}

  /**
   * Claims the key, or returns false if it is taken. While another transaction holds the same key
   * uncommitted, this waits for its outcome.
   */
  boolean tryInsert(Entry entry, Instant now);

  /**
   * The response to an earlier identical request, or empty if the key is unused. Fails with
   * IDEMPOTENCY_KEY_REUSED if the key served a different request.
   */
  <T> Optional<CommandResult<T>> replay(
      UUID merchantId, String key, String fingerprint, Class<T> responseType);
}
