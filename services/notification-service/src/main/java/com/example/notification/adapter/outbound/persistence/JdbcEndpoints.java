package com.example.notification.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.notification.domain.model.Endpoint;
import com.example.notification.domain.port.Endpoints;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcEndpoints implements Endpoints {

  private final JdbcClient jdbc;

  JdbcEndpoints(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void lockMerchant(UUID merchantId) {
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:merchantId, 0))")
        .param("merchantId", merchantId.toString())
        .query((rs, row) -> true)
        .single();
  }

  @Override
  public int count(UUID merchantId) {
    return jdbc.sql(
            """
            SELECT count(*) FROM webhook_endpoints
            WHERE merchant_id = :merchantId AND status <> 'DELETED'
            """)
        .param("merchantId", merchantId)
        .query(Integer.class)
        .single();
  }

  @Override
  public boolean insert(Endpoint endpoint, byte[] secret) {
    return jdbc.sql(
                """
                INSERT INTO webhook_endpoints (id, merchant_id, url, status, secret, created_at,
                                               updated_at)
                VALUES (:id, :merchantId, :url, :status, :secret, :at, :at)
                ON CONFLICT (merchant_id, url) WHERE status <> 'DELETED' DO NOTHING
                """)
            .param("id", endpoint.id())
            .param("merchantId", endpoint.merchantId())
            .param("url", endpoint.url())
            .param("status", endpoint.status().name())
            .param("secret", secret)
            .param("at", endpoint.createdAt().atOffset(UTC))
            .update()
        == 1;
  }

  @Override
  public List<Endpoint> list(UUID merchantId) {
    return jdbc.sql(
            """
            SELECT * FROM webhook_endpoints
            WHERE merchant_id = :merchantId AND status <> 'DELETED' ORDER BY id
            """)
        .param("merchantId", merchantId)
        .query(JdbcEndpoints::map)
        .list();
  }

  @Override
  public Optional<Endpoint> find(UUID merchantId, UUID id) {
    return find(merchantId, id, "");
  }

  @Override
  public Optional<Endpoint> findForUpdate(UUID merchantId, UUID id) {
    return find(merchantId, id, " FOR UPDATE");
  }

  private Optional<Endpoint> find(UUID merchantId, UUID id, String locking) {
    return jdbc.sql(
            "SELECT * FROM webhook_endpoints"
                + " WHERE merchant_id = :merchantId AND id = :id AND status <> 'DELETED'"
                + locking)
        .param("merchantId", merchantId)
        .param("id", id)
        .query(JdbcEndpoints::map)
        .optional();
  }

  @Override
  public List<UUID> activeForShare(UUID merchantId) {
    return jdbc.sql(
            """
            SELECT id FROM webhook_endpoints
            WHERE merchant_id = :merchantId AND status = 'ACTIVE' ORDER BY id FOR SHARE
            """)
        .param("merchantId", merchantId)
        .query(UUID.class)
        .list();
  }

  @Override
  public Secrets secrets(UUID id, Instant now) {
    return jdbc.sql(
            """
            SELECT secret, CASE WHEN previous_secret_expires_at > :now THEN previous_secret END
            FROM webhook_endpoints WHERE id = :id
            """)
        .param("now", now.atOffset(UTC))
        .param("id", id)
        .query((rs, row) -> new Secrets(rs.getBytes(1), rs.getBytes(2)))
        .single();
  }

  @Override
  public boolean startVerification(UUID id, Instant now, Duration interval) {
    return jdbc.sql(
                """
                UPDATE webhook_endpoints SET last_verification_at = :now
                WHERE id = :id
                  AND (last_verification_at IS NULL OR last_verification_at <= :before)
                """)
            .param("now", now.atOffset(UTC))
            .param("before", now.minus(interval).atOffset(UTC))
            .param("id", id)
            .update()
        == 1;
  }

  @Override
  public void activate(UUID id, Instant now) {
    jdbc.sql("UPDATE webhook_endpoints SET status = 'ACTIVE', updated_at = :now WHERE id = :id")
        .param("now", now.atOffset(UTC))
        .param("id", id)
        .update();
  }

  @Override
  public void rotateSecret(UUID id, byte[] secret, Instant previousExpiresAt, Instant now) {
    jdbc.sql(
            """
            UPDATE webhook_endpoints
            SET previous_secret = secret, previous_secret_expires_at = :expires,
                secret = :secret, updated_at = :now
            WHERE id = :id
            """)
        .param("expires", previousExpiresAt.atOffset(UTC))
        .param("secret", secret)
        .param("now", now.atOffset(UTC))
        .param("id", id)
        .update();
  }

  @Override
  public void delete(UUID id, Instant now) {
    jdbc.sql(
            """
            UPDATE webhook_endpoints
            SET status = 'DELETED', secret = NULL, previous_secret = NULL,
                previous_secret_expires_at = NULL, updated_at = :now
            WHERE id = :id
            """)
        .param("now", now.atOffset(UTC))
        .param("id", id)
        .update();
  }

  private static Endpoint map(ResultSet rs, int row) throws SQLException {
    return new Endpoint(
        rs.getObject("id", UUID.class),
        rs.getObject("merchant_id", UUID.class),
        rs.getString("url"),
        Endpoint.Status.valueOf(rs.getString("status")),
        instant(rs, "previous_secret_expires_at"),
        instant(rs, "created_at"),
        instant(rs, "updated_at"));
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }
}
