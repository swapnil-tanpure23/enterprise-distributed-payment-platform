package com.example.ledger.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.ledger.domain.model.Journal;
import com.example.ledger.domain.model.JournalLine;
import com.example.ledger.domain.port.Journals;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.CurrencyCode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcJournals implements Journals {

  private final JdbcClient jdbc;

  JdbcJournals(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public boolean insert(Journal journal) {
    int added =
        jdbc.sql(
                """
                INSERT INTO journal_transactions (id, source_operation_id, transaction_type,
                    payment_id, description, line_count, posted_by, correlation_id, posted_at)
                VALUES (:id, :operationId, :type, :paymentId, :description, :lines, :postedBy,
                        :correlationId, :postedAt)
                ON CONFLICT (source_operation_id) DO NOTHING
                """)
            .param("id", journal.id())
            .param("operationId", journal.operationId())
            .param("type", journal.type().name())
            .param("paymentId", journal.paymentId())
            .param("description", journal.description())
            .param("lines", journal.lines().size())
            .param("postedBy", journal.postedBy())
            .param("correlationId", CorrelationId.acceptOrCreate(CorrelationId.current()))
            .param("postedAt", journal.postedAt().atOffset(UTC))
            .update();
    if (added == 0) {
      return false;
    }
    int number = 0;
    for (JournalLine line : journal.lines()) {
      insertLine(journal.id(), ++number, line);
    }
    return true;
  }

  private void insertLine(UUID journalId, int number, JournalLine line) {
    int added =
        jdbc.sql(
                """
                INSERT INTO journal_lines (journal_transaction_id, line_number, account_id,
                                           currency, debit_minor, credit_minor)
                SELECT :journalId, :number, id, :currency, :debit, :credit
                FROM ledger_accounts WHERE account_code = :code
                """)
            .param("journalId", journalId)
            .param("number", number)
            .param("currency", line.currency().name())
            .param("debit", line.debitMinor())
            .param("credit", line.creditMinor())
            .param("code", line.accountCode())
            .update();
    if (added != 1) {
      throw new IllegalStateException("Account " + line.accountCode() + " does not exist");
    }
  }

  @Override
  public Optional<Journal> findByOperation(UUID operationId) {
    return find("source_operation_id", operationId).stream().findFirst();
  }

  @Override
  public List<Journal> findByPayment(UUID paymentId) {
    return find("payment_id", paymentId);
  }

  private List<Journal> find(String column, UUID value) {
    return jdbc.sql(
            "SELECT * FROM journal_transactions WHERE "
                + column
                + " = :value ORDER BY posted_at, id")
        .param("value", value)
        .query(
            (rs, row) -> {
              UUID id = rs.getObject("id", UUID.class);
              return new Journal(
                  id,
                  rs.getObject("source_operation_id", UUID.class),
                  Journal.Type.valueOf(rs.getString("transaction_type")),
                  rs.getObject("payment_id", UUID.class),
                  rs.getString("description"),
                  lines(id),
                  rs.getString("posted_by"),
                  rs.getObject("posted_at", OffsetDateTime.class).toInstant());
            })
        .list();
  }

  private List<JournalLine> lines(UUID journalId) {
    return jdbc.sql(
            """
            SELECT a.account_code, l.currency, l.debit_minor, l.credit_minor
            FROM journal_lines l JOIN ledger_accounts a ON a.id = l.account_id
            WHERE l.journal_transaction_id = :id ORDER BY l.line_number
            """)
        .param("id", journalId)
        .query(
            (rs, row) ->
                new JournalLine(
                    rs.getString(1),
                    CurrencyCode.valueOf(rs.getString(2)),
                    rs.getLong(3),
                    rs.getLong(4)))
        .list();
  }
}
