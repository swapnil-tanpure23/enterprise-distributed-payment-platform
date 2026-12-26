package com.example.merchant.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.merchant.domain.exception.MerchantException;
import com.example.merchant.domain.model.Merchant;
import com.example.merchant.domain.model.MerchantLimits;
import com.example.merchant.domain.model.MerchantStatus;
import com.example.merchant.domain.port.MerchantRepository;
import com.example.platform.kernel.CurrencyCode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcMerchantRepository implements MerchantRepository {

  private static final String SELECT =
      """
      SELECT m.*, l.per_transaction_limit_minor, l.daily_limit_minor
      FROM merchants m JOIN merchant_limits l ON l.merchant_id = m.id
      WHERE m.id = :id
      """;

  private final JdbcClient jdbc;

  JdbcMerchantRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Merchant m) {
    try {
      jdbc.sql(
              """
              INSERT INTO merchants (id, external_reference, legal_name, display_name, status,
                                     default_currency, created_at, updated_at)
              VALUES (:id, :externalReference, :legalName, :displayName, :status,
                      :currency, :createdAt, :updatedAt)
              """)
          .param("id", m.id())
          .param("externalReference", m.externalReference())
          .param("legalName", m.legalName())
          .param("displayName", m.displayName())
          .param("status", m.status().name())
          .param("currency", m.currency().name())
          .param("createdAt", m.createdAt().atOffset(UTC))
          .param("updatedAt", m.updatedAt().atOffset(UTC))
          .update();
    } catch (DuplicateKeyException e) {
      throw new MerchantException(
          MerchantException.Reason.DUPLICATE_EXTERNAL_REFERENCE,
          "A merchant with this external reference already exists.");
    }
    jdbc.sql(
            """
            INSERT INTO merchant_limits (merchant_id, per_transaction_limit_minor,
                                         daily_limit_minor, updated_at)
            VALUES (:id, :perTransaction, :daily, :updatedAt)
            """)
        .param("id", m.id())
        .param("perTransaction", m.limits().perTransactionMinor())
        .param("daily", m.limits().dailyMinor())
        .param("updatedAt", m.updatedAt().atOffset(UTC))
        .update();
  }

  @Override
  public void update(Merchant m) {
    jdbc.sql("UPDATE merchants SET status = :status, updated_at = :updatedAt WHERE id = :id")
        .param("status", m.status().name())
        .param("updatedAt", m.updatedAt().atOffset(UTC))
        .param("id", m.id())
        .update();
    jdbc.sql(
            """
            UPDATE merchant_limits
            SET per_transaction_limit_minor = :perTransaction, daily_limit_minor = :daily,
                updated_at = :updatedAt
            WHERE merchant_id = :id
            """)
        .param("perTransaction", m.limits().perTransactionMinor())
        .param("daily", m.limits().dailyMinor())
        .param("updatedAt", m.updatedAt().atOffset(UTC))
        .param("id", m.id())
        .update();
  }

  @Override
  public Optional<Merchant> find(UUID id) {
    return jdbc.sql(SELECT).param("id", id).query(JdbcMerchantRepository::map).optional();
  }

  @Override
  public Optional<Merchant> findForUpdate(UUID id) {
    return jdbc.sql(SELECT + " FOR UPDATE OF m")
        .param("id", id)
        .query(JdbcMerchantRepository::map)
        .optional();
  }

  private static Merchant map(ResultSet rs, int row) throws SQLException {
    return new Merchant(
        rs.getObject("id", UUID.class),
        rs.getString("external_reference"),
        rs.getString("legal_name"),
        rs.getString("display_name"),
        MerchantStatus.valueOf(rs.getString("status")),
        CurrencyCode.valueOf(rs.getString("default_currency")),
        new MerchantLimits(
            rs.getLong("per_transaction_limit_minor"), rs.getLong("daily_limit_minor")),
        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
        rs.getObject("updated_at", OffsetDateTime.class).toInstant());
  }
}
