package com.example.ledger.adapter.outbound.persistence;

import com.example.ledger.domain.model.Account;
import com.example.ledger.domain.model.AccountType;
import com.example.ledger.domain.port.Accounts;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.UuidV7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAccounts implements Accounts {

  private final JdbcClient jdbc;
  private final Clock clock;

  JdbcAccounts(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  public void open(Account account) {
    jdbc.sql(
            """
            INSERT INTO ledger_accounts (id, account_code, account_name, account_type,
                                         owner_reference, currency)
            VALUES (:id, :code, :name, :type, :merchantId, :currency)
            ON CONFLICT (account_code) DO NOTHING
            """)
        .param("id", UuidV7.generate(clock.instant()))
        .param("code", account.code())
        .param("name", account.name())
        .param("type", account.type().name())
        .param("merchantId", account.merchantId())
        .param("currency", account.currency().name())
        .update();
  }

  @Override
  public Map<String, Account> find(Collection<String> codes) {
    return jdbc
        .sql("SELECT * FROM ledger_accounts WHERE account_code = ANY(:codes)")
        .param("codes", codes.toArray(String[]::new))
        .query(JdbcAccounts::map)
        .list()
        .stream()
        .collect(Collectors.toMap(Account::code, Function.identity()));
  }

  @Override
  public List<Account> list(UUID merchantId, String afterCode, int limit) {
    return jdbc.sql(
            """
            SELECT * FROM ledger_accounts
            WHERE (:merchantId::uuid IS NULL OR owner_reference = :merchantId)
              AND (:afterCode::varchar IS NULL OR account_code > :afterCode)
            ORDER BY account_code LIMIT :limit
            """)
        .param("merchantId", merchantId)
        .param("afterCode", afterCode)
        .param("limit", limit)
        .query(JdbcAccounts::map)
        .list();
  }

  private static Account map(ResultSet rs, int row) throws SQLException {
    return new Account(
        rs.getString("account_code"),
        rs.getString("account_name"),
        AccountType.valueOf(rs.getString("account_type")),
        rs.getObject("owner_reference", UUID.class),
        CurrencyCode.valueOf(rs.getString("currency")));
  }
}
