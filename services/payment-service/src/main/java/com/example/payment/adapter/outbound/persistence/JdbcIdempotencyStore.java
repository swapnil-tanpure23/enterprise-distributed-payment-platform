package com.example.payment.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.payment.application.CommandResult;
import com.example.payment.application.IdempotencyStore;
import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.exception.PaymentException.Reason;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcIdempotencyStore implements IdempotencyStore {

  private final JdbcClient jdbc;
  private final ObjectMapper json;

  JdbcIdempotencyStore(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Override
  public boolean tryInsert(Entry entry, Instant now) {
    return jdbc.sql(
                """
                INSERT INTO idempotency_records (merchant_id, idempotency_key, request_fingerprint,
                                                 resource_id, response_status, response_body,
                                                 created_at)
                VALUES (:merchantId, :key, :fingerprint, :resourceId, :status, :body::jsonb, :now)
                ON CONFLICT (merchant_id, idempotency_key) DO NOTHING
                """)
            .param("merchantId", entry.merchantId())
            .param("key", entry.key())
            .param("fingerprint", entry.fingerprint())
            .param("resourceId", entry.resourceId())
            .param("status", entry.responseStatus())
            .param("body", write(entry.response()))
            .param("now", now.atOffset(UTC))
            .update()
        == 1;
  }

  @Override
  public <T> Optional<CommandResult<T>> replay(
      UUID merchantId, String key, String fingerprint, Class<T> responseType) {
    return jdbc.sql(
            """
            SELECT request_fingerprint, response_status, response_body FROM idempotency_records
            WHERE merchant_id = :merchantId AND idempotency_key = :key
            """)
        .param("merchantId", merchantId)
        .param("key", key)
        .query(
            (rs, row) -> {
              if (!rs.getString("request_fingerprint").equals(fingerprint)) {
                throw new PaymentException(
                    Reason.IDEMPOTENCY_KEY_REUSED,
                    "This idempotency key was already used for a different request.");
              }
              return new CommandResult<>(
                  read(rs.getString("response_body"), responseType),
                  rs.getInt("response_status"),
                  true);
            })
        .optional();
  }

  private String write(Object response) {
    try {
      return json.writeValueAsString(response);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("The response is not serializable", e);
    }
  }

  private <T> T read(String body, Class<T> type) {
    try {
      return json.readValue(body, type);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Stored idempotent response is unreadable", e);
    }
  }
}
