package com.example.ledger.application;

import com.example.ledger.domain.model.Account;
import com.example.ledger.domain.model.Journal;
import com.example.ledger.domain.port.Accounts;
import com.example.ledger.domain.port.Balances;
import com.example.ledger.domain.port.Journals;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the ledger, checks it, and rebuilds what is derived from it. */
@Service
public class LedgerQueryService {

  /** The balance is positive when the account has grown, whatever its type. */
  public record AccountBalance(Account account, long balanceMinor) {}

  private static final Logger LOG = LoggerFactory.getLogger(LedgerQueryService.class);

  private final Accounts accounts;
  private final Journals journals;
  private final Balances balances;

  public LedgerQueryService(Accounts accounts, Journals journals, Balances balances) {
    this.accounts = accounts;
    this.journals = journals;
    this.balances = balances;
  }

  @Transactional(readOnly = true)
  public List<AccountBalance> balances(UUID merchantId, String afterCode, int limit) {
    List<Account> found = accounts.list(merchantId, afterCode, limit);
    var amounts = balances.of(found.stream().map(Account::code).toList());
    return found.stream()
        .map(a -> new AccountBalance(a, a.type().balance(amounts.get(a.code()))))
        .toList();
  }

  @Transactional(readOnly = true)
  public List<Journal> journalsOf(UUID paymentId) {
    return journals.findByPayment(paymentId);
  }

  @Transactional(readOnly = true)
  public Balances.Check check() {
    return balances.check();
  }

  /** Returns what was wrong before. */
  @Transactional
  public Balances.Check rebuildBalances(String analyst) {
    Balances.Check before = balances.check();
    balances.rebuild();
    LOG.warn("Balances rebuilt by {}. Wrong before: {}", analyst, before.wrongBalances());
    return before;
  }
}
