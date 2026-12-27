package com.example.payment.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.payment.application.RefundStore;
import com.example.payment.domain.model.Money;
import com.example.payment.domain.model.Refund;
import com.example.payment.domain.model.RefundReason;
import com.example.payment.domain.model.RefundStatus;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.CurrencyCode;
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
class JdbcRefundStore implements RefundStore {

  private final JdbcClient jdbc;

  JdbcRefundStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Refund refund, Progress progress) {
    var d = refund.details();
    jdbc.sql(
            """
            INSERT INTO refunds (id, payment_id, merchant_id, amount_minor, currency, reason,
                                 requested_by, status, requests_sent, next_request_at, created_at,
                                 updated_at)
            VALUES (:id, :paymentId, :merchantId, :amount, :currency, :reason,
                    :requestedBy, :status, :requestsSent, :nextRequestAt, :createdAt, :createdAt)
            """)
        .param("id", d.id())
        .param("paymentId", d.paymentId())
        .param("merchantId", d.merchantId())
        .param("amount", d.money().amountMinor())
        .param("currency", d.money().currency().name())
        .param("reason", d.reason().name())
        .param("requestedBy", d.requestedBy())
        .param("status", refund.status().name())
        .param("requestsSent", progress.requestsSent())
        .param("nextRequestAt", nullable(progress.nextRequestAt()))
        .param("createdAt", d.createdAt().atOffset(UTC))
        .update();
    insertTransition(refund, null);
  }

  @Override
  public void update(Refund refund, Progress progress) {
    RefundStatus before = find(refund.id()).orElseThrow().refund().status();
    if (before != refund.status()) {
      insertTransition(refund, before);
    }
    jdbc.sql(
            """
            UPDATE refunds
            SET status = :status, provider_reference = :reference, failure_code = :failureCode,
                requests_sent = :requestsSent, next_request_at = :nextRequestAt,
                updated_at = :updatedAt, version = version + 1
            WHERE id = :id
            """)
        .param("status", refund.status().name())
        .param("reference", refund.providerReference())
        .param("failureCode", refund.failureCode())
        .param("requestsSent", progress.requestsSent())
        .param("nextRequestAt", nullable(progress.nextRequestAt()))
        .param("updatedAt", refund.updatedAt().atOffset(UTC))
        .param("id", refund.id())
        .update();
  }

  @Override
  public Optional<Stored> find(UUID refundId) {
    return jdbc.sql("SELECT * FROM refunds WHERE id = :id")
        .param("id", refundId)
        .query(
            (rs, row) -> {
              var next = rs.getObject("next_request_at", OffsetDateTime.class);
              return new Stored(
                  map(rs, row),
                  rs.getLong("version"),
                  new Progress(rs.getInt("requests_sent"), next == null ? null : next.toInstant()));
            })
        .optional();
  }

  @Override
  public Optional<Refund> find(UUID merchantId, UUID paymentId, UUID refundId) {
    return jdbc.sql(
            """
            SELECT * FROM refunds
            WHERE merchant_id = :merchantId AND payment_id = :paymentId AND id = :id
            """)
        .param("merchantId", merchantId)
        .param("paymentId", paymentId)
        .param("id", refundId)
        .query(JdbcRefundStore::map)
        .optional();
  }

  @Override
  public List<Refund> list(UUID merchantId, UUID paymentId, int limit) {
    return jdbc.sql(
            """
            SELECT * FROM refunds WHERE merchant_id = :merchantId AND payment_id = :paymentId
            ORDER BY created_at DESC, id DESC LIMIT :limit
            """)
        .param("merchantId", merchantId)
        .param("paymentId", paymentId)
        .param("limit", limit)
        .query(JdbcRefundStore::map)
        .list();
  }

  @Override
  public List<UUID> overdue(Instant now, int limit) {
    return jdbc.sql(
            """
            SELECT id FROM refunds WHERE next_request_at <= :now
            ORDER BY next_request_at LIMIT :limit
            """)
        .param("now", now.atOffset(UTC))
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  private void insertTransition(Refund refund, RefundStatus from) {
    jdbc.sql(
            """
            INSERT INTO refund_state_transitions (refund_id, from_status, to_status,
                                                  correlation_id, occurred_at)
            VALUES (:id, :from, :to, :correlationId, :at)
            """)
        .param("id", refund.id())
        .param("from", from == null ? null : from.name())
        .param("to", refund.status().name())
        .param("correlationId", CorrelationId.current())
        .param("at", refund.updatedAt().atOffset(UTC))
        .update();
  }

  private static OffsetDateTime nullable(Instant instant) {
    return instant == null ? null : instant.atOffset(UTC);
  }

  private static Refund map(ResultSet rs, int row) throws SQLException {
    return Refund.restore(
        new Refund.Details(
            rs.getObject("id", UUID.class),
            rs.getObject("payment_id", UUID.class),
            rs.getObject("merchant_id", UUID.class),
            new Money(rs.getLong("amount_minor"), CurrencyCode.valueOf(rs.getString("currency"))),
            RefundReason.valueOf(rs.getString("reason")),
            rs.getString("requested_by"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant()),
        RefundStatus.valueOf(rs.getString("status")),
        rs.getString("failure_code"),
        rs.getString("provider_reference"),
        rs.getObject("updated_at", OffsetDateTime.class).toInstant());
  }
}
