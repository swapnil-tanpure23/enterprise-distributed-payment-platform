package com.example.payment.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.exception.PaymentException.Reason;
import com.example.payment.domain.model.CaptureMode;
import com.example.payment.domain.model.Money;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.PaymentStatus;
import com.example.payment.domain.model.StateTransition;
import com.example.payment.domain.port.PaymentRepository;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.UuidV7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcPaymentRepository implements PaymentRepository {

  private static final String SELECT =
      """
      SELECT p.*, (SELECT max(t.sequence) FROM payment_state_transitions t
                   WHERE t.payment_id = p.id) AS transition_count
      FROM payments p
      """;
  private static final String SELECT_OWN = SELECT + " WHERE p.merchant_id = :merchantId";

  private final JdbcClient jdbc;

  JdbcPaymentRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Payment payment) {
    var d = payment.details();
    try {
      jdbc.sql(
              """
              INSERT INTO payments (id, merchant_id, merchant_reference, amount_minor, currency,
                                    payment_method_token_ref, capture_mode, description, status,
                                    version, created_at, updated_at)
              VALUES (:id, :merchantId, :merchantReference, :amount, :currency,
                      :token, :captureMode, :description, :status,
                      0, :createdAt, :updatedAt)
              """)
          .param("id", d.id())
          .param("merchantId", d.merchantId())
          .param("merchantReference", d.merchantReference())
          .param("amount", d.money().amountMinor())
          .param("currency", d.money().currency().name())
          .param("token", d.paymentMethodToken())
          .param("captureMode", d.captureMode().name())
          .param("description", d.description())
          .param("status", payment.status().name())
          .param("createdAt", d.createdAt().atOffset(UTC))
          .param("updatedAt", payment.updatedAt().atOffset(UTC))
          .update();
    } catch (DuplicateKeyException e) {
      throw new PaymentException(
          Reason.DUPLICATE_MERCHANT_REFERENCE,
          "A payment with this merchant reference already exists.");
    }
    insertTransitions(payment);
  }

  @Override
  public void update(Payment payment) {
    int updated =
        jdbc.sql(
                """
                UPDATE payments
                SET status = :status, provider_reference = :providerReference,
                    failure_code = :failureCode, refunded_minor = :refunded,
                    refund_pending_minor = :refundPending, updated_at = :updatedAt,
                    version = version + 1
                WHERE id = :id AND version = :version
                """)
            .param("status", payment.status().name())
            .param("providerReference", payment.providerReference())
            .param("failureCode", payment.failureCode())
            .param("refunded", payment.refunded())
            .param("refundPending", payment.refundPending())
            .param("updatedAt", payment.updatedAt().atOffset(UTC))
            .param("id", payment.id())
            .param("version", payment.version())
            .update();
    if (updated == 0) {
      throw new PaymentException(
          Reason.CONCURRENT_MODIFICATION, "The payment changed while it was being updated.");
    }
    insertTransitions(payment);
  }

  @Override
  public Optional<Payment> find(UUID merchantId, UUID paymentId) {
    return byId(SELECT_OWN + " AND p.id = :id", merchantId, paymentId);
  }

  @Override
  public Optional<Payment> findForUpdate(UUID merchantId, UUID paymentId) {
    return byId(SELECT_OWN + " AND p.id = :id FOR UPDATE OF p", merchantId, paymentId);
  }

  @Override
  public Optional<Payment> findForUpdate(UUID paymentId) {
    return jdbc.sql(SELECT + " WHERE p.id = :id FOR UPDATE OF p")
        .param("id", paymentId)
        .query(JdbcPaymentRepository::mapPayment)
        .optional();
  }

  @Override
  public List<Payment> search(UUID merchantId, Filter filter, int limit) {
    StringBuilder sql = new StringBuilder(SELECT_OWN);
    Map<String, Object> params = new HashMap<>();
    params.put("merchantId", merchantId);
    params.put("limit", limit);
    if (filter.merchantReference() != null) {
      sql.append(" AND p.merchant_reference = :merchantReference");
      params.put("merchantReference", filter.merchantReference());
    }
    if (filter.status() != null) {
      sql.append(" AND p.status = :status");
      params.put("status", filter.status().name());
    }
    if (filter.createdFrom() != null) {
      sql.append(" AND p.created_at >= :createdFrom");
      params.put("createdFrom", filter.createdFrom().atOffset(UTC));
    }
    if (filter.createdTo() != null) {
      sql.append(" AND p.created_at < :createdTo");
      params.put("createdTo", filter.createdTo().atOffset(UTC));
    }
    if (filter.after() != null) {
      sql.append(" AND (p.created_at, p.id) < (:cursorCreatedAt, :cursorId)");
      params.put("cursorCreatedAt", filter.after().createdAt().atOffset(UTC));
      params.put("cursorId", filter.after().id());
    }
    sql.append(" ORDER BY p.created_at DESC, p.id DESC LIMIT :limit");
    return jdbc.sql(sql.toString()).params(params).query(JdbcPaymentRepository::mapPayment).list();
  }

  @Override
  public List<StateTransition> transitions(UUID merchantId, UUID paymentId) {
    return jdbc.sql(
            """
            SELECT t.* FROM payment_state_transitions t JOIN payments p ON p.id = t.payment_id
            WHERE p.merchant_id = :merchantId AND p.id = :id
            ORDER BY t.sequence
            """)
        .param("merchantId", merchantId)
        .param("id", paymentId)
        .query(JdbcPaymentRepository::mapTransition)
        .list();
  }

  private Optional<Payment> byId(String sql, UUID merchantId, UUID paymentId) {
    return jdbc.sql(sql)
        .param("merchantId", merchantId)
        .param("id", paymentId)
        .query(JdbcPaymentRepository::mapPayment)
        .optional();
  }

  private void insertTransitions(Payment payment) {
    for (StateTransition t : payment.newTransitions()) {
      jdbc.sql(
              """
              INSERT INTO payment_state_transitions (id, payment_id, sequence, from_status,
                                                     to_status, reason_code, correlation_id,
                                                     occurred_at)
              VALUES (:id, :paymentId, :sequence, :from, :to, :reason, :correlationId, :at)
              """)
          .param("id", UuidV7.generate(t.occurredAt()))
          .param("paymentId", payment.id())
          .param("sequence", t.sequence())
          .param("from", t.from() == null ? null : t.from().name())
          .param("to", t.to().name())
          .param("reason", t.reasonCode())
          .param("correlationId", CorrelationId.current())
          .param("at", t.occurredAt().atOffset(UTC))
          .update();
    }
  }

  private static Payment mapPayment(ResultSet rs, int row) throws SQLException {
    var details =
        new Payment.Details(
            rs.getObject("id", UUID.class),
            rs.getObject("merchant_id", UUID.class),
            rs.getString("merchant_reference"),
            new Money(rs.getLong("amount_minor"), CurrencyCode.valueOf(rs.getString("currency"))),
            rs.getString("payment_method_token_ref"),
            CaptureMode.valueOf(rs.getString("capture_mode")),
            rs.getString("description"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());
    return Payment.restore(
        details,
        PaymentStatus.valueOf(rs.getString("status")),
        rs.getString("provider_reference"),
        rs.getString("failure_code"),
        rs.getLong("version"),
        rs.getInt("transition_count"),
        rs.getLong("refunded_minor"),
        rs.getLong("refund_pending_minor"),
        rs.getObject("updated_at", OffsetDateTime.class).toInstant());
  }

  private static StateTransition mapTransition(ResultSet rs, int row) throws SQLException {
    String from = rs.getString("from_status");
    return new StateTransition(
        rs.getInt("sequence"),
        from == null ? null : PaymentStatus.valueOf(from),
        PaymentStatus.valueOf(rs.getString("to_status")),
        rs.getString("reason_code"),
        rs.getObject("occurred_at", OffsetDateTime.class).toInstant());
  }
}
