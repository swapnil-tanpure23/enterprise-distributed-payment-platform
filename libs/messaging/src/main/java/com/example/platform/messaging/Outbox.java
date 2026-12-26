package com.example.platform.messaging;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.UuidV7;
import io.micrometer.tracing.Tracer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Records events in the same transaction as the state change they describe. */
public class Outbox {

  /** An event to publish. {@code data} becomes the envelope's data. */
  public record Event(
      String topic,
      String type,
      int schemaVersion,
      String aggregateType,
      UUID aggregateId,
      long aggregateVersion,
      UUID causationId,
      Instant occurredAt,
      Object data) {}

  private final JdbcClient jdbc;
  private final EventCodec codec;
  private final Tracer tracer;
  private final String producer;

  public Outbox(JdbcClient jdbc, EventCodec codec, Tracer tracer, String producer) {
    this.jdbc = jdbc;
    this.codec = codec;
    this.tracer = tracer;
    this.producer = producer;
  }

  /**
   * Appends an event keyed by its aggregate ID. Refuses to run outside a transaction, where the
   * event could survive without its state change.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void append(Event event) {
    UUID eventId = UuidV7.generate(event.occurredAt());
    var envelope =
        new EventEnvelope(
            eventId,
            event.type(),
            event.schemaVersion(),
            event.occurredAt(),
            producer,
            event.aggregateType(),
            event.aggregateId(),
            event.aggregateVersion(),
            CorrelationId.acceptOrCreate(CorrelationId.current()),
            event.causationId(),
            TraceParent.of(tracer.currentSpan()),
            codec.toJson(event.data()));
    jdbc.sql(
            """
            INSERT INTO outbox_events (id, topic, partition_key, aggregate_type, aggregate_id,
                                       event_type, schema_version, payload, occurred_at)
            VALUES (:id, :topic, :key, :aggregateType, :aggregateId,
                    :type, :schemaVersion, :payload::jsonb, :occurredAt)
            """)
        .param("id", eventId)
        .param("topic", event.topic())
        .param("key", event.aggregateId().toString())
        .param("aggregateType", event.aggregateType())
        .param("aggregateId", event.aggregateId())
        .param("type", event.type())
        .param("schemaVersion", event.schemaVersion())
        .param("payload", codec.write(envelope))
        .param("occurredAt", event.occurredAt().atOffset(ZoneOffset.UTC))
        .update();
  }
}
