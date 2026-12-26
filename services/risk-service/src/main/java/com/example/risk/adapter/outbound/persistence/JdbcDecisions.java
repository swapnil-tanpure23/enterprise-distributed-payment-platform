package com.example.risk.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.risk.domain.model.Assessment;
import com.example.risk.domain.model.Decision;
import com.example.risk.domain.model.PaymentToAssess;
import com.example.risk.domain.port.Decisions;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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
class JdbcDecisions implements Decisions {

  private final JdbcClient jdbc;
  private final ObjectMapper json;

  JdbcDecisions(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Override
  public void insert(PaymentToAssess payment, Assessment assessment, Instant now) {
    jdbc.sql(
            """
            INSERT INTO risk_decisions (payment_id, merchant_id, amount_minor, currency,
                                        payment_method_token_ref, requested_at, decision,
                                        reason_codes, rule_set_version, decided_at)
            VALUES (:paymentId, :merchantId, :amount, :currency, :token, :requestedAt, :decision,
                    :reasons::jsonb, :version, :now)
            """)
        .param("paymentId", payment.paymentId())
        .param("merchantId", payment.merchantId())
        .param("amount", payment.amountMinor())
        .param("currency", payment.currency())
        .param("token", payment.paymentMethodToken())
        .param("requestedAt", payment.requestedAt().atOffset(UTC))
        .param("decision", assessment.decision().name())
        .param("reasons", write(assessment.reasonCodes()))
        .param("version", assessment.ruleSetVersion())
        .param("now", now.atOffset(UTC))
        .update();
  }

  @Override
  public Optional<Decided> find(UUID paymentId) {
    return find("SELECT * FROM risk_decisions WHERE payment_id = :id", paymentId);
  }

  @Override
  public Optional<Decided> findForUpdate(UUID paymentId) {
    return find("SELECT * FROM risk_decisions WHERE payment_id = :id FOR UPDATE", paymentId);
  }

  @Override
  public void insertReview(UUID paymentId, Review review) {
    jdbc.sql(
            """
            INSERT INTO risk_reviews (payment_id, decision, note, reviewed_by, reviewed_at)
            VALUES (:paymentId, :decision, :note, :reviewedBy, :reviewedAt)
            """)
        .param("paymentId", paymentId)
        .param("decision", review.decision().name())
        .param("note", review.note())
        .param("reviewedBy", review.reviewedBy())
        .param("reviewedAt", review.reviewedAt().atOffset(UTC))
        .update();
  }

  @Override
  public Optional<Review> findReview(UUID paymentId) {
    return jdbc.sql("SELECT * FROM risk_reviews WHERE payment_id = :id")
        .param("id", paymentId)
        .query(
            (rs, row) ->
                new Review(
                    Decision.valueOf(rs.getString("decision")),
                    rs.getString("note"),
                    rs.getString("reviewed_by"),
                    instant(rs, "reviewed_at")))
        .optional();
  }

  @Override
  public List<Decided> awaitingReview(int limit) {
    return jdbc.sql(
            """
            SELECT * FROM risk_decisions d
            WHERE decision = 'REVIEW'
              AND NOT EXISTS (SELECT 1 FROM risk_reviews r WHERE r.payment_id = d.payment_id)
            ORDER BY decided_at LIMIT :limit
            """)
        .param("limit", limit)
        .query(this::map)
        .list();
  }

  private Optional<Decided> find(String sql, UUID paymentId) {
    return jdbc.sql(sql).param("id", paymentId).query(this::map).optional();
  }

  private Decided map(ResultSet rs, int row) throws SQLException {
    return new Decided(
        new PaymentToAssess(
            rs.getObject("payment_id", UUID.class),
            rs.getObject("merchant_id", UUID.class),
            rs.getLong("amount_minor"),
            rs.getString("currency"),
            rs.getString("payment_method_token_ref"),
            instant(rs, "requested_at")),
        new Assessment(
            Decision.valueOf(rs.getString("decision")),
            read(rs.getString("reason_codes")),
            rs.getString("rule_set_version")),
        instant(rs, "decided_at"));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, OffsetDateTime.class).toInstant();
  }

  private String write(List<String> reasons) {
    try {
      return json.writeValueAsString(reasons);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Reason codes are not serializable", e);
    }
  }

  private List<String> read(String reasons) {
    try {
      return List.of(json.readValue(reasons, String[].class));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Stored reason codes are unreadable", e);
    }
  }
}
