package com.example.notification.adapter.outbound.persistence;

import static com.example.notification.adapter.outbound.persistence.JdbcEndpoints.instant;
import static java.time.ZoneOffset.UTC;

import com.example.notification.domain.model.Attempt;
import com.example.notification.domain.model.Delivery;
import com.example.notification.domain.port.Deliveries;
import com.example.notification.domain.port.Endpoints.Secrets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDeliveries implements Deliveries {

  private final JdbcClient jdbc;

  JdbcDeliveries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(NewDelivery d) {
    jdbc.sql(
            """
            INSERT INTO webhook_deliveries (id, endpoint_id, merchant_id, event_id, event_type,
                payload, status, next_attempt_at, correlation_id, traceparent, created_at,
                updated_at)
            VALUES (:id, :endpointId, :merchantId, :eventId, :eventType,
                :payload, 'PENDING', :at, :correlationId, :traceparent, :at, :at)
            ON CONFLICT (endpoint_id, event_id) DO NOTHING
            """)
        .param("id", d.id())
        .param("endpointId", d.endpointId())
        .param("merchantId", d.merchantId())
        .param("eventId", d.eventId())
        .param("eventType", d.eventType())
        .param("payload", d.payload())
        .param("correlationId", d.correlationId())
        .param("traceparent", d.traceparent())
        .param("at", d.createdAt().atOffset(UTC))
        .update();
  }

  /** Looks at each endpoint separately, so a long queue of one does not slow down the others. */
  @Override
  public List<Claimed> claim(int limit, int perEndpoint, Duration lease) {
    return jdbc.sql(
            """
            WITH endpoints AS (
                SELECT e.id, :perEndpoint - (
                    SELECT count(*) FROM webhook_deliveries b
                    WHERE b.endpoint_id = e.id AND b.in_flight AND b.next_attempt_at > now()
                ) AS free
                FROM webhook_endpoints e WHERE e.status = 'ACTIVE'
            ), due AS MATERIALIZED (
                SELECT d.id
                FROM endpoints e
                CROSS JOIN LATERAL (
                    SELECT c.id FROM webhook_deliveries c
                    WHERE c.endpoint_id = e.id AND c.next_attempt_at <= now()
                    ORDER BY c.next_attempt_at
                    LIMIT greatest(e.free, 0)
                ) candidate
                JOIN webhook_deliveries d ON d.id = candidate.id
                WHERE d.next_attempt_at <= now()
                ORDER BY d.next_attempt_at
                LIMIT :limit
                FOR UPDATE OF d SKIP LOCKED
            )
            UPDATE webhook_deliveries d
            SET in_flight = TRUE,
                attempt_count = d.attempt_count + 1,
                round_attempts = d.round_attempts + 1,
                next_attempt_at = now() + make_interval(secs => :lease),
                version = d.version + 1,
                updated_at = now()
            FROM due, webhook_endpoints e
            WHERE d.id = due.id AND e.id = d.endpoint_id
            RETURNING d.*, e.url, e.secret,
                CASE WHEN e.previous_secret_expires_at > now() THEN e.previous_secret END AS previous
            """)
        .param("limit", limit)
        .param("perEndpoint", perEndpoint)
        .param("lease", lease.toMillis() / 1000.0)
        .query(
            (rs, row) ->
                new Claimed(
                    rs.getObject("id", UUID.class),
                    rs.getObject("endpoint_id", UUID.class),
                    rs.getObject("event_id", UUID.class),
                    rs.getString("url"),
                    new Secrets(rs.getBytes("secret"), rs.getBytes("previous")),
                    rs.getString("payload"),
                    rs.getInt("attempt_count"),
                    rs.getInt("round_attempts"),
                    rs.getLong("version"),
                    rs.getString("correlation_id"),
                    rs.getString("traceparent")))
        .list();
  }

  @Override
  public void recordAttempt(UUID deliveryId, Attempt attempt) {
    jdbc.sql(
            """
            INSERT INTO webhook_attempts (delivery_id, number, attempted_at, duration_ms,
                                          http_status, error_code)
            VALUES (:id, :number, :at, :duration, :httpStatus, :errorCode)
            """)
        .param("id", deliveryId)
        .param("number", attempt.number())
        .param("at", attempt.attemptedAt().atOffset(UTC))
        .param("duration", attempt.duration().toMillis())
        .param("httpStatus", attempt.httpStatus())
        .param("errorCode", attempt.errorCode())
        .update();
  }

  @Override
  public boolean delivered(Claimed claim, Attempt attempt) {
    return finish(claim, attempt, Delivery.Status.DELIVERED, null);
  }

  @Override
  public boolean retryLater(Claimed claim, Attempt attempt, Duration delay) {
    return finish(claim, attempt, Delivery.Status.PENDING, delay);
  }

  @Override
  public boolean failed(Claimed claim, Attempt attempt) {
    return finish(claim, attempt, Delivery.Status.FAILED, null);
  }

  private boolean finish(Claimed claim, Attempt attempt, Delivery.Status status, Duration delay) {
    return jdbc.sql(
                """
                UPDATE webhook_deliveries
                SET status = :status, in_flight = FALSE, updated_at = now(),
                    next_attempt_at = now() + make_interval(secs => :delay),
                    delivered_at = CASE WHEN :status = 'DELIVERED' THEN now() ELSE delivered_at END,
                    last_http_status = :httpStatus, last_error_code = :errorCode
                WHERE id = :id AND version = :version AND status = 'PENDING'
                """)
            .param("status", status.name())
            .param("delay", delay == null ? null : delay.toMillis() / 1000.0, Types.DOUBLE)
            .param("httpStatus", attempt.httpStatus())
            .param("errorCode", attempt.errorCode())
            .param("id", claim.id())
            .param("version", claim.version())
            .update()
        == 1;
  }

  @Override
  public void cancelPending(UUID endpointId, Instant now) {
    jdbc.sql(
            """
            UPDATE webhook_deliveries
            SET status = 'CANCELLED', next_attempt_at = NULL, in_flight = FALSE, updated_at = :now
            WHERE endpoint_id = :id AND next_attempt_at IS NOT NULL
            """)
        .param("now", now.atOffset(UTC))
        .param("id", endpointId)
        .update();
  }

  @Override
  public Optional<Delivery> find(UUID merchantId, UUID id) {
    return jdbc.sql("SELECT * FROM webhook_deliveries WHERE merchant_id = :merchantId AND id = :id")
        .param("merchantId", merchantId)
        .param("id", id)
        .query(JdbcDeliveries::map)
        .optional();
  }

  @Override
  public List<Delivery> search(UUID merchantId, Filter filter, int limit) {
    String conditions =
        (filter.endpointId() == null ? "" : " AND endpoint_id = :endpointId")
            + (filter.status() == null ? "" : " AND status = :status")
            + (filter.before() == null ? "" : " AND id < :before");
    var query =
        jdbc.sql(
                "SELECT * FROM webhook_deliveries WHERE merchant_id = :merchantId"
                    + conditions
                    + " ORDER BY id DESC LIMIT :limit")
            .param("merchantId", merchantId)
            .param("limit", limit);
    if (filter.endpointId() != null) {
      query = query.param("endpointId", filter.endpointId());
    }
    if (filter.status() != null) {
      query = query.param("status", filter.status().name());
    }
    if (filter.before() != null) {
      query = query.param("before", filter.before());
    }
    return query.query(JdbcDeliveries::map).list();
  }

  @Override
  public List<Attempt> attempts(UUID deliveryId) {
    return jdbc.sql("SELECT * FROM webhook_attempts WHERE delivery_id = :id ORDER BY number")
        .param("id", deliveryId)
        .query(
            (rs, row) ->
                new Attempt(
                    rs.getInt("number"),
                    instant(rs, "attempted_at"),
                    Duration.ofMillis(rs.getInt("duration_ms")),
                    rs.getObject("http_status", Integer.class),
                    rs.getString("error_code")))
        .list();
  }

  @Override
  public boolean replay(UUID id, Instant now) {
    return jdbc.sql(
                """
                UPDATE webhook_deliveries
                SET status = 'PENDING', next_attempt_at = :now, round_attempts = 0, updated_at = :now
                WHERE id = :id AND status <> 'PENDING'
                """)
            .param("now", now.atOffset(UTC))
            .param("id", id)
            .update()
        == 1;
  }

  private static Delivery map(ResultSet rs, int row) throws SQLException {
    return new Delivery(
        rs.getObject("id", UUID.class),
        rs.getObject("endpoint_id", UUID.class),
        rs.getObject("event_id", UUID.class),
        rs.getString("event_type"),
        Delivery.Status.valueOf(rs.getString("status")),
        rs.getInt("attempt_count"),
        instant(rs, "next_attempt_at"),
        rs.getObject("last_http_status", Integer.class),
        rs.getString("last_error_code"),
        instant(rs, "created_at"),
        instant(rs, "delivered_at"));
  }
}
