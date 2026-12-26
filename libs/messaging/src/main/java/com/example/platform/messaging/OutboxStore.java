package com.example.platform.messaging;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The relay's view of the outbox table. Every method is one short statement, so no transaction or
 * lock is held while the relay waits for Kafka.
 */
public class OutboxStore {

  /** An event leased to one relay. {@code attempt} counts from 1. */
  public record Claimed(UUID id, String topic, String key, String payload, int attempt) {}

  /** {@code oldestAgeSeconds} is 0 when nothing is waiting. */
  public record Backlog(long count, double oldestAgeSeconds) {}

  private final JdbcClient jdbc;

  public OutboxStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Leases unpublished events that no other relay holds. A lease that runs out, because its relay
   * died, makes the event available again.
   *
   * <p>An event waits while an earlier one with the same topic and key is unpublished. That keeps
   * each key in order across several relays and after failures.
   */
  public List<Claimed> claim(int limit, Duration lease) {
    return jdbc.sql(
            """
            WITH due AS MATERIALIZED (
                SELECT e.id FROM outbox_events e
                WHERE e.published_at IS NULL
                  AND (e.claimed_until IS NULL OR e.claimed_until < now())
                  AND NOT EXISTS (
                      SELECT 1 FROM outbox_events earlier
                      WHERE earlier.published_at IS NULL
                        AND earlier.topic = e.topic
                        AND earlier.partition_key = e.partition_key
                        AND earlier.sequence < e.sequence)
                ORDER BY e.sequence
                LIMIT :limit
                FOR UPDATE OF e SKIP LOCKED
            )
            UPDATE outbox_events o
            SET claimed_until = now() + make_interval(secs => :leaseSeconds),
                publish_attempts = o.publish_attempts + 1
            FROM due WHERE o.id = due.id
            RETURNING o.id, o.topic, o.partition_key, o.payload, o.publish_attempts
            """)
        .param("limit", limit)
        .param("leaseSeconds", seconds(lease))
        .query(
            (rs, row) ->
                new Claimed(
                    rs.getObject("id", UUID.class),
                    rs.getString("topic"),
                    rs.getString("partition_key"),
                    rs.getString("payload"),
                    rs.getInt("publish_attempts")))
        .list();
  }

  /** Call only after the broker has acknowledged the events. */
  public void markPublished(Collection<UUID> ids) {
    if (!ids.isEmpty()) {
      jdbc.sql(
              """
              UPDATE outbox_events
              SET published_at = now(), claimed_until = NULL, last_error = NULL
              WHERE id IN (:ids) AND published_at IS NULL
              """)
          .param("ids", ids)
          .update();
    }
  }

  /** Keeps the event and holds it back for the given delay. */
  public void markFailed(UUID id, String error, Duration retryAfter) {
    jdbc.sql(
            """
            UPDATE outbox_events
            SET last_error = :error, claimed_until = now() + make_interval(secs => :delaySeconds)
            WHERE id = :id AND published_at IS NULL
            """)
        .param("error", error)
        .param("delaySeconds", seconds(retryAfter))
        .param("id", id)
        .update();
  }

  /** Returns events that were claimed but never sent. */
  public void release(Collection<UUID> ids) {
    if (!ids.isEmpty()) {
      jdbc.sql(
              """
              UPDATE outbox_events
              SET claimed_until = NULL, publish_attempts = publish_attempts - 1
              WHERE id IN (:ids) AND published_at IS NULL
              """)
          .param("ids", ids)
          .update();
    }
  }

  public Backlog backlog() {
    return jdbc.sql(
            """
            SELECT count(*) AS waiting,
                   coalesce(extract(epoch FROM now() - min(created_at)), 0) AS oldest
            FROM outbox_events WHERE published_at IS NULL
            """)
        .query((rs, row) -> new Backlog(rs.getLong("waiting"), rs.getDouble("oldest")))
        .single();
  }

  private static double seconds(Duration duration) {
    return duration.toMillis() / 1000.0;
  }
}
