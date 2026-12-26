package com.example.payment.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.payment.application.SagaStore;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcSagaStore implements SagaStore {

  private final JdbcClient jdbc;

  JdbcSagaStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Saga saga, Instant now) {
    write(
        """
        INSERT INTO payment_sagas (payment_id, current_step, operation_id, requests_sent,
                                   next_request_at, started_at, updated_at)
        VALUES (:paymentId, :step, :operationId, :requestsSent, :nextRequestAt, :now, :now)
        """,
        saga,
        now);
  }

  @Override
  public void update(Saga saga, Instant now) {
    write(
        """
        UPDATE payment_sagas
        SET current_step = :step, operation_id = :operationId, requests_sent = :requestsSent,
            next_request_at = :nextRequestAt, updated_at = :now
        WHERE payment_id = :paymentId
        """,
        saga,
        now);
  }

  @Override
  public Optional<Saga> find(UUID paymentId) {
    return jdbc.sql("SELECT * FROM payment_sagas WHERE payment_id = :id")
        .param("id", paymentId)
        .query(
            (rs, row) -> {
              var next = rs.getObject("next_request_at", OffsetDateTime.class);
              return new Saga(
                  paymentId,
                  Step.valueOf(rs.getString("current_step")),
                  rs.getObject("operation_id", UUID.class),
                  rs.getInt("requests_sent"),
                  next == null ? null : next.toInstant());
            })
        .optional();
  }

  @Override
  public List<UUID> overdue(Instant now, int limit) {
    return jdbc.sql(
            """
            SELECT payment_id FROM payment_sagas WHERE next_request_at <= :now
            ORDER BY next_request_at LIMIT :limit
            """)
        .param("now", now.atOffset(UTC))
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  private void write(String sql, Saga saga, Instant now) {
    var next = saga.nextRequestAt();
    int rows =
        jdbc.sql(sql)
            .param("paymentId", saga.paymentId())
            .param("step", saga.step().name())
            .param("operationId", saga.operationId())
            .param("requestsSent", saga.requestsSent())
            .param("nextRequestAt", next == null ? null : next.atOffset(UTC))
            .param("now", now.atOffset(UTC))
            .update();
    if (rows != 1) {
      throw new IllegalStateException("Payment " + saga.paymentId() + " has no saga");
    }
  }
}
