package com.example.notification.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * Where a merchant wants its webhooks.
 *
 * @param previousSecretExpiresAt until when the secret before the last rotation signs too; null if
 *     there is none
 */
public record Endpoint(
    UUID id,
    UUID merchantId,
    String url,
    Status status,
    Instant previousSecretExpiresAt,
    Instant createdAt,
    Instant updatedAt) {

  public enum Status {
    /** Has not yet proven that it wants our webhooks. Receives nothing. */
    PENDING_VERIFICATION,
    ACTIVE,
    DELETED
  }
}
