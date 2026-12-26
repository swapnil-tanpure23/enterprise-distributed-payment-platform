package com.example.merchant.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.merchant.domain.model.ApiCredential;
import com.example.merchant.domain.port.CredentialRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcCredentialRepository implements CredentialRepository {

  private final JdbcClient jdbc;

  JdbcCredentialRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(ApiCredential c) {
    jdbc.sql(
            """
            INSERT INTO merchant_credentials (id, merchant_id, credential_prefix, secret_hash,
                                              status, created_at)
            VALUES (:id, :merchantId, :prefix, :hash, 'ACTIVE', :createdAt)
            """)
        .param("id", c.id())
        .param("merchantId", c.merchantId())
        .param("prefix", c.prefix())
        .param("hash", c.secretHash())
        .param("createdAt", c.createdAt().atOffset(UTC))
        .update();
  }

  @Override
  public void update(ApiCredential c) {
    jdbc.sql(
            """
            UPDATE merchant_credentials
            SET status = :status, expires_at = :expiresAt, revoked_at = :revokedAt
            WHERE id = :id
            """)
        .param("status", c.revokedAt() == null ? "ACTIVE" : "REVOKED")
        .param("expiresAt", offset(c.expiresAt()))
        .param("revokedAt", offset(c.revokedAt()))
        .param("id", c.id())
        .update();
  }

  @Override
  public Optional<ApiCredential> findByPrefix(String prefix) {
    return jdbc.sql("SELECT * FROM merchant_credentials WHERE credential_prefix = :prefix")
        .param("prefix", prefix)
        .query(JdbcCredentialRepository::map)
        .optional();
  }

  @Override
  public Optional<ApiCredential> findForUpdate(UUID merchantId, UUID credentialId) {
    return jdbc.sql(
            """
            SELECT * FROM merchant_credentials
            WHERE id = :id AND merchant_id = :merchantId
            FOR UPDATE
            """)
        .param("id", credentialId)
        .param("merchantId", merchantId)
        .query(JdbcCredentialRepository::map)
        .optional();
  }

  @Override
  public List<ApiCredential> findByMerchant(UUID merchantId) {
    return jdbc.sql(
            "SELECT * FROM merchant_credentials WHERE merchant_id = :id ORDER BY created_at DESC")
        .param("id", merchantId)
        .query(JdbcCredentialRepository::map)
        .list();
  }

  private static ApiCredential map(ResultSet rs, int row) throws SQLException {
    return new ApiCredential(
        rs.getObject("id", UUID.class),
        rs.getObject("merchant_id", UUID.class),
        rs.getString("credential_prefix"),
        rs.getString("secret_hash"),
        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
        instant(rs, "expires_at"),
        instant(rs, "revoked_at"));
  }

  private static OffsetDateTime offset(Instant instant) {
    return instant == null ? null : instant.atOffset(UTC);
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }
}
