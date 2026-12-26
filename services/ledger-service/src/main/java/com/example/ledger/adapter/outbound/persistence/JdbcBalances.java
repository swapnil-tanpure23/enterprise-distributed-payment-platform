package com.example.ledger.adapter.outbound.persistence;

import com.example.ledger.domain.model.Journal;
import com.example.ledger.domain.model.JournalLine;
import com.example.ledger.domain.port.Balances;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcBalances implements Balances {

  private record CodeAndBalance(String code, long balance) {}

  private final JdbcClient jdbc;

  JdbcBalances(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void apply(Journal journal) {
    // Sorted, so that two postings never lock the same accounts in opposite order.
    var changes = new TreeMap<String, Long>();
    for (JournalLine line : journal.lines()) {
      changes.merge(line.accountCode(), line.debitMinusCredit(), Math::addExact);
    }
    changes.forEach(
        (code, change) ->
            jdbc.sql(
                    """
                    INSERT INTO account_balance_projection AS b (account_id, balance_minor)
                    SELECT id, :change FROM ledger_accounts WHERE account_code = :code
                    ON CONFLICT (account_id) DO UPDATE
                    SET balance_minor = b.balance_minor + excluded.balance_minor, updated_at = now()
                    """)
                .param("change", change)
                .param("code", code)
                .update());
  }

  @Override
  public Map<String, Long> of(Collection<String> accountCodes) {
    return jdbc
        .sql(
            """
            SELECT a.account_code, coalesce(b.balance_minor, 0) AS balance
            FROM ledger_accounts a LEFT JOIN account_balance_projection b ON b.account_id = a.id
            WHERE a.account_code = ANY(:codes)
            """)
        .param("codes", accountCodes.toArray(String[]::new))
        .query((rs, row) -> new CodeAndBalance(rs.getString(1), rs.getLong(2)))
        .list()
        .stream()
        .collect(Collectors.toMap(CodeAndBalance::code, CodeAndBalance::balance));
  }

  @Override
  public void rebuild() {
    // Waits for postings that already changed a balance, and makes later ones wait. Whoever has
    // added lines but no balance yet adds its change on top once this has committed.
    jdbc.sql("LOCK TABLE account_balance_projection IN EXCLUSIVE MODE").update();
    jdbc.sql("DELETE FROM account_balance_projection").update();
    jdbc.sql(
            """
            INSERT INTO account_balance_projection (account_id, balance_minor)
            SELECT account_id, sum(debit_minor - credit_minor) FROM journal_lines
            GROUP BY account_id
            """)
        .update();
  }

  /** One statement, so that it sees one moment even while postings go on. */
  @Override
  public Check check() {
    return jdbc.sql(
            """
            SELECT
                (SELECT count(DISTINCT journal_transaction_id) FROM (
                    SELECT journal_transaction_id FROM journal_lines
                    GROUP BY journal_transaction_id, currency
                    HAVING sum(debit_minor) <> sum(credit_minor)) AS unbalanced),
                (SELECT count(*) FROM (
                    SELECT account_id, sum(debit_minor - credit_minor) AS balance
                    FROM journal_lines GROUP BY account_id) AS journal
                 FULL JOIN account_balance_projection AS stored USING (account_id)
                 WHERE coalesce(journal.balance, 0) <> coalesce(stored.balance_minor, 0))
            """)
        .query((rs, row) -> new Check(rs.getLong(1), rs.getLong(2)))
        .single();
  }
}
