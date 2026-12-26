package com.example.platform.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/**
 * The published form of every event. See {@code contracts/events/event-envelope.v1.schema.json}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String producer,
    String aggregateType,
    UUID aggregateId,
    long aggregateVersion,
    String correlationId,
    UUID causationId,
    String traceparent,
    JsonNode data) {}
