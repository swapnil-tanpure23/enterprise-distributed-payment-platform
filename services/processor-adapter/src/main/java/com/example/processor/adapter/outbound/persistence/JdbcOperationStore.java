package com.example.processor.adapter.outbound.persistence;

import com.example.platform.kernel.UuidV7;
import com.example.processor.application.OperationStore;
import com.example.processor.domain.model.Charge;
import com.example.processor.domain.model.OperationStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcOperationStore implements OperationStore {

  private final JdbcClient jdbc;
  private final Clock clock;

  JdbcOperationStore(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  public boolean insert(NewOperation operation) {
    Charge charge = operation.charge();
    return jdbc.sql(
                """
                INSERT INTO provider_operations (id, internal_operation_id, payment_id,
                    operation_type, amount_minor, currency, payment_method_token_ref,
                    provider_name, provider_idempotency_key, status, next_attempt_at,
                    correlation_id, traceparent, requested_by_event)
                VALUES (:id, :operationId, :paymentId, 'CHARGE', :amount, :currency, :token,
                    :provider, :key, 'REQUESTED', now(), :correlationId, :traceparent, :event)
                ON CONFLICT (internal_operation_id) DO NOTHING
                """)
            .param("id", UuidV7.generate(clock.instant()))
            .param("operationId", charge.operationId())
            .param("paymentId", charge.paymentId())
            .param("amount", charge.amountMinor())
            .param("currency", charge.currency())
            .param("token", charge.paymentMethodToken())
            .param("provider", operation.provider())
            .param("key", charge.idempotencyKey())
            .param("correlationId", operation.correlationId())
            .param("traceparent", operation.traceparent())
            .param("event", operation.requestedByEvent())
            .update()
        == 1;
  }

  @Override
  public Optional<Finished> findFinished(UUID operationId) {
    return jdbc.sql(
            """
            SELECT * FROM provider_operations
            WHERE internal_operation_id = :id AND next_attempt_at IS NULL
            """)
        .param("id", operationId)
        .query(
            (rs, row) ->
                new Finished(
                    operationId,
                    rs.getObject("payment_id", UUID.class),
                    OperationStatus.valueOf(rs.getString("status")),
                    rs.getString("provider_reference"),
                    rs.getString("response_code"),
                    rs.getLong("version")))
        .optional();
  }

  @Override
  public List<Claimed> claim(int limit, Duration lease) {
    return jdbc.sql(
            """
            WITH due AS MATERIALIZED (
                SELECT id FROM provider_operations
                WHERE next_attempt_at <= now()
                ORDER BY next_attempt_at
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
            )
            UPDATE provider_operations o
            SET status = CASE o.status WHEN 'REQUESTED' THEN 'IN_FLIGHT' ELSE 'UNKNOWN' END,
                attempts = CASE o.status WHEN 'IN_FLIGHT' THEN 1 ELSE o.attempts + 1 END,
                next_attempt_at = now() + make_interval(secs => :lease),
                version = o.version + 1,
                updated_at = now()
            FROM due WHERE o.id = due.id
            RETURNING o.*
            """)
        .param("limit", limit)
        .param("lease", lease.toMillis() / 1000.0)
        .query(JdbcOperationStore::mapClaimed)
        .list();
  }

  @Override
  public boolean retryLater(Claimed claim, OperationStatus status, Duration delay) {
    return jdbc.sql(
                """
                UPDATE provider_operations
                SET attempts = CASE WHEN status = :status OR :status = 'REQUESTED'
                                    THEN attempts ELSE 0 END,
                    unknown_reported = unknown_reported OR :status = 'UNKNOWN',
                    status = :status,
                    next_attempt_at = now() + make_interval(secs => :delay),
                    updated_at = now()
                WHERE internal_operation_id = :id AND version = :version
                  AND next_attempt_at IS NOT NULL
                """)
            .param("status", status.name())
            .param("delay", delay.toMillis() / 1000.0)
            .param("id", claim.charge().operationId())
            .param("version", claim.version())
            .update()
        == 1;
  }

  @Override
  public boolean finish(Claimed claim, OperationStatus status, String reference, String code) {
    return jdbc.sql(
                """
                UPDATE provider_operations
                SET status = :status, provider_reference = :reference, response_code = :code,
                    next_attempt_at = NULL, updated_at = now()
                WHERE internal_operation_id = :id AND version = :version
                  AND next_attempt_at IS NOT NULL
                """)
            .param("status", status.name())
            .param("reference", reference)
            .param("code", code)
            .param("id", claim.charge().operationId())
            .param("version", claim.version())
            .update()
        == 1;
  }

  private static Claimed mapClaimed(ResultSet rs, int row) throws SQLException {
    return new Claimed(
        new Charge(
            rs.getObject("internal_operation_id", UUID.class),
            rs.getObject("payment_id", UUID.class),
            rs.getLong("amount_minor"),
            rs.getString("currency"),
            rs.getString("payment_method_token_ref")),
        OperationStatus.valueOf(rs.getString("status")),
        rs.getInt("attempts"),
        rs.getLong("version"),
        rs.getBoolean("unknown_reported"),
        rs.getString("correlation_id"),
        rs.getString("traceparent"),
        rs.getObject("requested_by_event", UUID.class));
  }
}
