package com.example.reconciliation.adapter.outbound.persistence;

import com.example.platform.kernel.CurrencyCode;
import com.example.reconciliation.application.Settlements;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.SettlementRow;
import com.example.reconciliation.domain.policy.MatchingPolicy.Earlier;
import com.example.reconciliation.domain.policy.SettlementReader.Line;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcSettlements implements Settlements {

  /** Any number that nothing else in this database locks. */
  private static final long LOCK = 6_001;

  /**
   * An analyst has closed this mismatch, so a later row may state the same transaction correctly.
   */
  private static final String SUPERSEDED =
      """
      EXISTS (SELECT 1 FROM reconciliation_exceptions x
              WHERE x.row_id = e.id AND x.status = 'CLOSED' AND x.decided_by <> 'system'
                AND x.category LIKE '%_MISMATCH')""";

  /**
   * Picks the rows first, so that a batch costs the same however large the file is. The operation
   * named by our reference wins over one with the provider's reference.
   */
  private static final String CANDIDATES =
      """
      SELECT r.id AS row_id, r.line_number, r.row_reference,
          r.provider_reference AS row_provider_reference, r.our_reference, r.status AS row_status, r.amount_minor AS row_amount,
          r.currency AS row_currency, r.occurred_at,
          EXISTS (SELECT 1 FROM settlement_rows e
                  WHERE e.row_reference = r.row_reference AND e.id < r.id
                    AND e.file_id <> r.file_id
                    AND (e.provider_reference, e.our_reference, e.status, e.amount_minor,
                         e.currency, e.occurred_at)
                        IS NOT DISTINCT FROM
                        (r.provider_reference, r.our_reference, r.status, r.amount_minor,
                         r.currency, r.occurred_at)) AS identical,
          EXISTS (SELECT 1 FROM settlement_rows e
                  WHERE e.row_reference = r.row_reference AND e.id < r.id AND NOT %1$s)
              OR EXISTS (SELECT 1 FROM settlement_rows e
                  WHERE e.provider_reference = r.provider_reference AND e.id < r.id
                    AND NOT %1$s) AS similar,
          o.id AS operation_id, o.payment_id, o.type, o.outcome, o.provider_reference,
          o.amount_minor, o.currency, o.requested_at, o.completed_at
      FROM (SELECT * FROM settlement_rows WHERE match_status <> 'INVALID_ROW' AND {rows}) r
      LEFT JOIN LATERAL (
          SELECT * FROM (
              SELECT 1 AS rank, a.* FROM operations a WHERE a.id = CASE
                  WHEN r.our_reference ~* '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$'
                  THEN r.our_reference::uuid END
              UNION ALL
              SELECT 2 AS rank, b.* FROM operations b
              WHERE b.provider_reference = r.provider_reference
          ) either ORDER BY rank LIMIT 1
      ) o ON TRUE
      ORDER BY r.id
      """
          .formatted(SUPERSEDED);

  private final JdbcClient jdbc;

  JdbcSettlements(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void lock() {
    jdbc.sql("SELECT pg_advisory_xact_lock(:lock)")
        .param("lock", LOCK)
        .query((rs, row) -> 1)
        .list();
  }

  @Override
  public Optional<UUID> importedAs(String checksum) {
    return jdbc.sql(
            "SELECT id FROM settlement_files WHERE checksum = :checksum AND status = 'IMPORTED'")
        .param("checksum", checksum)
        .query(UUID.class)
        .optional();
  }

  @Override
  public boolean isImported(UUID fileId) {
    return jdbc.sql("SELECT count(*) FROM settlement_files WHERE id = :id AND status = 'IMPORTED'")
            .param("id", fileId)
            .query(Integer.class)
            .single()
        == 1;
  }

  @Override
  public void insertFile(NewFile file) {
    jdbc.sql(
            """
            INSERT INTO settlement_files (id, object_name, checksum, status, period_from,
                                          period_to, received_at)
            VALUES (:id, :name, :checksum, 'IMPORTED', :from, :to, :at)
            """)
        .param("id", file.id())
        .param("name", file.name())
        .param("checksum", file.checksum())
        .param("from", Jdbc.utc(file.from()))
        .param("to", Jdbc.utc(file.to()))
        .param("at", Jdbc.utc(file.receivedAt()))
        .update();
  }

  @Override
  public void insertRejected(RejectedFile file) {
    jdbc.sql(
            """
            INSERT INTO settlement_files (id, object_name, checksum, status, rejection, received_at)
            VALUES (:id, :name, :checksum, 'REJECTED', :reason, :at)
            """)
        .param("id", file.id())
        .param("name", file.name())
        .param("checksum", file.checksum())
        .param("reason", file.reason())
        .param("at", Jdbc.utc(file.receivedAt()))
        .update();
  }

  @Override
  public void insertRows(UUID fileId, List<Line> lines) {
    if (lines.isEmpty()) {
      return;
    }
    jdbc.sql(
            """
            WITH inserted AS (
                INSERT INTO settlement_rows (file_id, line_number, row_reference,
                    provider_reference, our_reference, status, amount_minor, currency, occurred_at,
                    reason, match_status)
                SELECT :fileId, n, r, p, o, s, a, c, t, e,
                    CASE WHEN r IS NULL THEN 'INVALID_ROW' ELSE 'NEW' END
                FROM unnest(:numbers::int[], :rows::text[], :providers::text[], :ours::text[],
                            :statuses::text[], :amounts::bigint[], :currencies::text[],
                            :times::timestamptz[], :errors::text[])
                    AS line (n, r, p, o, s, a, c, t, e)
                ORDER BY n
                RETURNING id, match_status
            )
            INSERT INTO reconciliation_exceptions (row_id, category)
            SELECT id, match_status FROM inserted WHERE match_status = 'INVALID_ROW' ORDER BY id
            """)
        .param("fileId", fileId)
        .param("numbers", lines.stream().map(Line::number).toArray(Integer[]::new))
        .param("rows", column(lines, SettlementRow::rowReference))
        .param("providers", column(lines, SettlementRow::providerReference))
        .param("ours", column(lines, SettlementRow::ourReference))
        .param("statuses", column(lines, r -> r.status().name()))
        .param("amounts", column(lines, r -> Long.toString(r.amountMinor())))
        .param("currencies", column(lines, r -> r.currency().name()))
        .param("times", column(lines, r -> r.occurredAt().toString()))
        .param("errors", lines.stream().map(Line::error).toArray(String[]::new))
        .update();
  }

  private static String[] column(List<Line> lines, Function<SettlementRow, String> value) {
    return lines.stream()
        .map(l -> l.row() == null ? null : value.apply(l.row()))
        .toArray(String[]::new);
  }

  @Override
  public void completeFile(UUID fileId) {
    int changed =
        jdbc.sql(
                """
                UPDATE settlement_files
                SET row_count = (SELECT count(*) FROM settlement_rows WHERE file_id = :id)
                WHERE id = :id AND NOT EXISTS (
                    SELECT 1 FROM settlement_rows WHERE file_id = :id AND match_status = 'NEW')
                """)
            .param("id", fileId)
            .update();
    if (changed != 1) {
      throw new IllegalStateException("Not every row of file " + fileId + " was judged");
    }
  }

  @Override
  public List<Candidate> candidates(UUID fileId, int afterLine, int limit) {
    String batch = "file_id = :fileId AND line_number > :after ORDER BY line_number LIMIT :limit";
    return jdbc.sql(CANDIDATES.replace("{rows}", batch))
        .param("fileId", fileId)
        .param("after", afterLine)
        .param("limit", limit)
        .query(JdbcSettlements::candidate)
        .list();
  }

  @Override
  public List<Candidate> candidates(Operation operation) {
    String rows =
        """
        id IN (
            SELECT id FROM settlement_rows WHERE our_reference IN (:id, upper(:id))
            UNION
            SELECT id FROM settlement_rows WHERE provider_reference = :reference)
        """;
    return jdbc.sql(CANDIDATES.replace("{rows}", rows))
        .param("id", operation.id().toString())
        .param("reference", operation.providerReference())
        .query(JdbcSettlements::candidate)
        .list();
  }

  private static Candidate candidate(ResultSet rs, int row) throws SQLException {
    var settlementRow =
        new SettlementRow(
            rs.getString("row_reference"),
            rs.getString("row_provider_reference"),
            rs.getString("our_reference"),
            SettlementRow.Status.valueOf(rs.getString("row_status")),
            rs.getLong("row_amount"),
            CurrencyCode.valueOf(rs.getString("row_currency")),
            Jdbc.instant(rs, "occurred_at"));
    Earlier earlier = Earlier.NONE;
    if (rs.getBoolean("identical")) {
      earlier = Earlier.IDENTICAL;
    } else if (rs.getBoolean("similar")) {
      earlier = Earlier.SIMILAR;
    }
    return new Candidate(
        rs.getLong("row_id"), rs.getInt("line_number"), settlementRow, Jdbc.operation(rs), earlier);
  }

  @Override
  public void save(List<Judged> judged) {
    Long[] ids = judged.stream().map(Judged::rowId).toArray(Long[]::new);
    jdbc.sql(
            """
            UPDATE settlement_rows r SET match_status = j.status, operation_id = j.operation
            FROM unnest(:ids::bigint[], :statuses::text[], :operations::uuid[])
                AS j (id, status, operation)
            WHERE r.id = j.id AND (r.match_status, r.operation_id)
                IS DISTINCT FROM (j.status, j.operation)
            """)
        .param("ids", ids)
        .param("statuses", judged.stream().map(j -> j.status().name()).toArray(String[]::new))
        .param("operations", judged.stream().map(Judged::operationId).toArray(UUID[]::new))
        .update();
    // What a person closed stays closed, unless the reason has changed since.
    jdbc.sql(
            """
            INSERT INTO reconciliation_exceptions AS e (row_id, category)
            SELECT id, match_status FROM settlement_rows
            WHERE id = ANY(:ids) AND match_status NOT IN ('MATCHED', 'REPEATED') ORDER BY id
            ON CONFLICT (row_id) DO UPDATE
            SET category = excluded.category, status = 'OPEN', closed_at = NULL,
                decided_by = NULL, note = NULL
            WHERE e.category <> excluded.category
                OR (e.status = 'CLOSED' AND e.decided_by = 'system')
            """)
        .param("ids", ids)
        .update();
    jdbc.sql(
            """
            UPDATE reconciliation_exceptions e
            SET status = 'CLOSED', closed_at = now(), decided_by = coalesce(decided_by, 'system')
            FROM settlement_rows r
            WHERE r.id = ANY(:ids) AND r.match_status IN ('MATCHED', 'REPEATED')
              AND e.row_id = r.id AND e.status <> 'CLOSED'
            """)
        .param("ids", ids)
        .update();
  }

  @Override
  public boolean store(Operation o) {
    int changed =
        jdbc.sql(
                """
                INSERT INTO operations AS known (id, payment_id, type, outcome, provider_reference,
                    amount_minor, currency, requested_at, completed_at)
                VALUES (:id, :paymentId, :type, :outcome, :reference, :amount, :currency,
                    :requestedAt, :completedAt)
                ON CONFLICT (id) DO UPDATE
                SET outcome = excluded.outcome, provider_reference = excluded.provider_reference,
                    updated_at = now()
                WHERE known.outcome = 'UNRESOLVED' AND excluded.outcome <> 'UNRESOLVED'
                """)
            .param("id", o.id())
            .param("paymentId", o.paymentId())
            .param("type", o.type().name())
            .param("outcome", o.outcome().name())
            .param("reference", o.providerReference())
            .param("amount", o.amountMinor())
            .param("currency", o.currency())
            .param("requestedAt", Jdbc.utc(o.requestedAt()))
            .param("completedAt", Jdbc.utc(o.completedAt()))
            .update();
    if (changed == 0 && !isKnown(o)) {
      throw new IllegalStateException("Operation " + o.id() + " is known with another outcome");
    }
    return changed == 1;
  }

  /** Hearing again that an operation is unresolved is no contradiction to a later outcome. */
  private boolean isKnown(Operation o) {
    return jdbc.sql(
                """
                SELECT count(*) FROM operations
                WHERE id = :id AND amount_minor = :amount AND currency = :currency
                  AND (:outcome = 'UNRESOLVED' OR (outcome = :outcome
                       AND provider_reference IS NOT DISTINCT FROM :reference))
                """)
            .param("id", o.id())
            .param("amount", o.amountMinor())
            .param("currency", o.currency())
            .param("outcome", o.outcome().name())
            .param("reference", o.providerReference(), Types.VARCHAR)
            .query(Integer.class)
            .single()
        == 1;
  }

  @Override
  public boolean hasUnexplainedRows(Operation operation, Duration tolerance) {
    return jdbc.sql(
            """
            SELECT EXISTS (
                SELECT 1 FROM reconciliation_exceptions e
                JOIN settlement_rows r ON r.id = e.row_id
                JOIN settlement_files f ON f.id = r.file_id
                WHERE e.status <> 'CLOSED' AND e.category IN ('INVALID_ROW', 'MISSING_INTERNAL')
                  AND tstzrange(f.period_from, f.period_to) && tstzrange(
                      :from::timestamptz - make_interval(secs => :tolerance),
                      :to::timestamptz + make_interval(secs => :tolerance), '[]'))
            """)
        .param("from", Jdbc.utc(operation.requestedAt()))
        .param("to", Jdbc.utc(operation.completedAt()))
        .param("tolerance", tolerance.toMillis() / 1000.0)
        .query(Boolean.class)
        .single();
  }

  @Override
  public void updateOperations(UUID operationId, UUID fileId, Duration tolerance) {
    String which =
        operationId != null
            ? "o.id = :operationId"
            : """
              (o.state = 'AWAITING_FILE' OR o.id IN (
                  SELECT operation_id FROM settlement_rows WHERE file_id = :fileId))
              """;
    // An operation is missing only if files cover all the time in which it can have happened.
    var update =
        jdbc.sql(
                """
                WITH covered AS (
                    SELECT range_agg(tstzrange(period_from, period_to)) AS periods
                    FROM settlement_files WHERE status = 'IMPORTED'
                ), judged AS (
                    SELECT o.id, CASE
                        WHEN 'MATCHED' = ANY(r.statuses) THEN 'MATCHED'
                        WHEN r.statuses IS NOT NULL THEN 'MISMATCHED'
                        WHEN o.outcome IN ('DECLINED', 'FAILED') THEN 'NOT_EXPECTED'
                        WHEN covered.periods @> tstzrange(
                                o.requested_at - make_interval(secs => :tolerance),
                                o.completed_at + make_interval(secs => :tolerance), '[]')
                            THEN 'MISSING'
                        ELSE 'AWAITING_FILE' END AS state
                    FROM operations o CROSS JOIN covered
                    LEFT JOIN LATERAL (
                        SELECT array_agg(match_status::text) AS statuses FROM settlement_rows
                        WHERE operation_id = o.id
                          AND match_status NOT IN ('REPEATED', 'DUPLICATE_PROVIDER_ROW')
                    ) r ON TRUE
                    WHERE %s
                ), changed AS (
                    UPDATE operations o SET state = j.state, updated_at = now()
                    FROM judged j WHERE o.id = j.id AND o.state <> j.state
                    RETURNING o.id, o.state
                ), opened AS (
                    INSERT INTO reconciliation_exceptions (operation_id, category)
                    SELECT id, 'MISSING_PROVIDER' FROM changed WHERE state = 'MISSING' ORDER BY id
                    ON CONFLICT (operation_id) WHERE row_id IS NULL DO UPDATE
                    SET status = 'OPEN', closed_at = NULL, decided_by = NULL, note = NULL
                )
                UPDATE reconciliation_exceptions e
                SET status = 'CLOSED', closed_at = now(),
                    decided_by = coalesce(decided_by, 'system')
                FROM changed c
                WHERE e.operation_id = c.id AND c.state <> 'MISSING' AND e.status <> 'CLOSED'
                """
                    .formatted(which))
            .param("tolerance", tolerance.toMillis() / 1000.0);
    update =
        operationId != null
            ? update.param("operationId", operationId)
            : update.param("fileId", fileId);
    update.update();
  }
}
