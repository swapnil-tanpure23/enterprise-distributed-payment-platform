package com.example.reconciliation.adapter.outbound.persistence;

import com.example.reconciliation.application.ExceptionQueue;
import com.example.reconciliation.domain.model.MatchStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcExceptionQueue implements ExceptionQueue {

  private static final String ENTRIES =
      """
      SELECT e.id, e.category, e.status, e.decided_by, e.note, e.opened_at, e.closed_at,
          r.reason, r.file_id, r.line_number, r.row_reference,
          r.provider_reference AS row_provider_reference, r.our_reference, r.status AS row_status,
          r.amount_minor AS row_amount, r.currency AS row_currency, r.occurred_at,
          o.id AS operation_id, o.payment_id, o.type, o.outcome, o.provider_reference,
          o.amount_minor, o.currency, o.requested_at, o.completed_at
      FROM reconciliation_exceptions e
      LEFT JOIN settlement_rows r ON r.id = e.row_id
      LEFT JOIN operations o ON o.id = coalesce(e.operation_id, r.operation_id)
      """;

  private final JdbcClient jdbc;

  JdbcExceptionQueue(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Entry> find(long id) {
    return jdbc.sql(ENTRIES + "WHERE e.id = :id")
        .param("id", id)
        .query(JdbcExceptionQueue::entry)
        .optional();
  }

  @Override
  public List<Entry> list(Filter filter, int limit) {
    return jdbc.sql(
            ENTRIES
                + """
                WHERE (:status::text IS NULL OR e.status = :status)
                  AND (:category::text IS NULL OR e.category = :category)
                  AND e.id > :after
                ORDER BY e.id LIMIT :limit
                """)
        .param("status", filter.status() == null ? null : filter.status().name())
        .param("category", filter.category() == null ? null : filter.category().name())
        .param("after", filter.after() == null ? 0 : filter.after())
        .param("limit", limit)
        .query(JdbcExceptionQueue::entry)
        .list();
  }

  @Override
  public void decide(
      long id, Status status, String decision, String analyst, String note, Instant now) {
    jdbc.sql(
            """
            WITH decided AS (
                UPDATE reconciliation_exceptions
                SET status = :status, decided_by = :analyst, note = :note,
                    closed_at = CASE WHEN :status = 'CLOSED' THEN :now::timestamptz END
                WHERE id = :id
                RETURNING id, category
            )
            INSERT INTO exception_decisions (exception_id, decision, category, decided_by, note,
                                             decided_at)
            SELECT id, :decision, category, :analyst, :note, :now FROM decided
            """)
        .param("status", status.name())
        .param("decision", decision)
        .param("analyst", analyst)
        .param("note", note)
        .param("now", Jdbc.utc(now))
        .param("id", id)
        .update();
  }

  @Override
  public List<File> files(UUID before, int limit) {
    return jdbc.sql(
            """
            SELECT * FROM settlement_files WHERE :before::uuid IS NULL OR id < :before
            ORDER BY id DESC LIMIT :limit
            """)
        .param("before", before)
        .param("limit", limit)
        .query(JdbcExceptionQueue::file)
        .list();
  }

  @Override
  public Optional<Report> report(UUID fileId) {
    return jdbc.sql("SELECT * FROM settlement_files WHERE id = :id")
        .param("id", fileId)
        .query(JdbcExceptionQueue::file)
        .optional()
        .map(file -> new Report(file, rows(fileId), totals(fileId)));
  }

  private List<Count> rows(UUID fileId) {
    return jdbc.sql(
            """
            SELECT match_status AS name, count(*) AS count FROM settlement_rows
            WHERE file_id = :id GROUP BY match_status ORDER BY match_status
            """)
        .param("id", fileId)
        .query(Count.class)
        .list();
  }

  private List<Total> totals(UUID fileId) {
    return jdbc.sql(
            """
            SELECT currency,
                coalesce(sum(amount_minor) FILTER (WHERE status = 'CAPTURED'), 0) AS captured_minor,
                coalesce(sum(amount_minor) FILTER (WHERE status = 'REFUNDED'), 0) AS refunded_minor
            FROM settlement_rows
            WHERE file_id = :id
              AND match_status NOT IN ('REPEATED', 'DUPLICATE_PROVIDER_ROW', 'INVALID_ROW')
            GROUP BY currency ORDER BY currency
            """)
        .param("id", fileId)
        .query(Total.class)
        .list();
  }

  @Override
  public Summary summary() {
    var operations =
        jdbc.sql("SELECT state AS name, count(*) AS count FROM operations GROUP BY 1 ORDER BY 1")
            .query(Count.class)
            .list();
    var exceptions =
        jdbc.sql(
                """
                SELECT category AS name, count(*) AS count FROM reconciliation_exceptions
                WHERE status <> 'CLOSED' GROUP BY 1 ORDER BY 1
                """)
            .query(Count.class)
            .list();
    Instant oldest =
        jdbc.sql("SELECT min(completed_at) AS oldest FROM operations WHERE state = 'AWAITING_FILE'")
            .query((rs, row) -> Optional.ofNullable(Jdbc.instant(rs, "oldest")))
            .single()
            .orElse(null);
    return new Summary(operations, exceptions, oldest);
  }

  private static File file(ResultSet rs, int row) throws SQLException {
    return new File(
        rs.getObject("id", UUID.class),
        rs.getString("object_name"),
        rs.getString("status"),
        rs.getString("rejection"),
        Jdbc.instant(rs, "period_from"),
        Jdbc.instant(rs, "period_to"),
        rs.getInt("row_count"),
        Jdbc.instant(rs, "received_at"));
  }

  private static Entry entry(ResultSet rs, int row) throws SQLException {
    UUID fileId = rs.getObject("file_id", UUID.class);
    Row settlementRow =
        fileId == null
            ? null
            : new Row(
                fileId,
                rs.getInt("line_number"),
                rs.getString("row_reference"),
                rs.getString("row_provider_reference"),
                rs.getString("our_reference"),
                rs.getString("row_status"),
                rs.getObject("row_amount", Long.class),
                rs.getString("row_currency"),
                Jdbc.instant(rs, "occurred_at"));
    return new Entry(
        rs.getLong("id"),
        MatchStatus.valueOf(rs.getString("category")),
        rs.getString("reason"),
        Status.valueOf(rs.getString("status")),
        Jdbc.instant(rs, "opened_at"),
        Jdbc.instant(rs, "closed_at"),
        rs.getString("decided_by"),
        rs.getString("note"),
        Jdbc.operation(rs),
        settlementRow);
  }
}
