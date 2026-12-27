package com.example.reconciliation.adapter.outbound.persistence;

import com.example.reconciliation.domain.model.Operation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Conversions shared by the repositories. */
final class Jdbc {

  private Jdbc() {}

  static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }

  static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }

  /** Reads all columns of "operations", or returns null if an outer join found none. */
  static Operation operation(ResultSet rs) throws SQLException {
    UUID paymentId = rs.getObject("payment_id", UUID.class);
    return paymentId == null
        ? null
        : new Operation(
            rs.getObject("operation_id", UUID.class),
            paymentId,
            Operation.Type.valueOf(rs.getString("type")),
            Operation.Outcome.valueOf(rs.getString("outcome")),
            rs.getString("provider_reference"),
            rs.getLong("amount_minor"),
            rs.getString("currency"),
            instant(rs, "requested_at"),
            instant(rs, "completed_at"));
  }
}
