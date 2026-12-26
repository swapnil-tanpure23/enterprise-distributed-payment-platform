package com.example.ledger.domain.port;

import com.example.ledger.domain.model.Account;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The chart of accounts. */
public interface Accounts {

  /** Adds the account unless it exists. */
  void open(Account account);

  /** The accounts that exist, by code. */
  Map<String, Account> find(Collection<String> codes);

  /**
   * In order of their codes.
   *
   * @param merchantId null for every account
   * @param afterCode null to start at the beginning
   */
  List<Account> list(UUID merchantId, String afterCode, int limit);
}
