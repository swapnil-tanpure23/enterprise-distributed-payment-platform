package com.example.notification.domain.model;

import java.time.Instant;
import java.util.UUID;

/**
 * One event on its way to one endpoint.
 *
 * @param nextAttemptAt null unless PENDING
 * @param lastHttpStatus null if the last attempt got no answer
 */
public record Delivery(
    UUID id,
    UUID endpointId,
    UUID eventId,
    String eventType,
    Status status,
    int attempts,
    Instant nextAttemptAt,
    Integer lastHttpStatus,
    String lastErrorCode,
    Instant createdAt,
    Instant deliveredAt) {

  public enum Status {
    PENDING,
    DELIVERED,
    /** All attempts failed. Can be replayed. */
    FAILED,
    /** Its endpoint was deleted first. */
    CANCELLED
  }
}
