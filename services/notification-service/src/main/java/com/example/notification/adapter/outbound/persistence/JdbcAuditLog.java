package com.example.notification.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.notification.domain.port.AuditLog;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.UuidV7;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAuditLog implements AuditLog {

  private final JdbcClient jdbc;
  private final ObjectMapper json;
  private final Clock clock;

  JdbcAuditLog(JdbcClient jdbc, ObjectMapper json, Clock clock) {
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
  }

  @Override
  public void record(
      String actor, String action, String targetType, UUID targetId, Map<String, Object> detail) {
    Instant now = clock.instant();
    jdbc.sql(
            """
            INSERT INTO audit_log (id, actor, action, target_type, target_id, detail,
                                   correlation_id, occurred_at)
            VALUES (:id, :actor, :action, :targetType, :targetId, :detail::jsonb,
                    :correlationId, :occurredAt)
            """)
        .param("id", UuidV7.generate(now))
        .param("actor", actor)
        .param("action", action)
        .param("targetType", targetType)
        .param("targetId", targetId)
        .param("detail", write(detail))
        .param("correlationId", CorrelationId.current())
        .param("occurredAt", now.atOffset(UTC))
        .update();
  }

  private String write(Map<String, Object> detail) {
    try {
      return json.writeValueAsString(detail);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Audit detail is not serializable", e);
    }
  }
}
