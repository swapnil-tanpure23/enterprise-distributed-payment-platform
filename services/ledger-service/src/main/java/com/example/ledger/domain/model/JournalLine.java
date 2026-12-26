package com.example.ledger.domain.model;

import com.example.ledger.domain.exception.LedgerException;
import com.example.ledger.domain.exception.LedgerException.Reason;
import com.example.platform.kernel.CurrencyCode;

/** One side of a journal. Exactly one of the two amounts is above zero, and the other is zero. */
public record JournalLine(
    String accountCode, CurrencyCode currency, long debitMinor, long creditMinor) {

  public JournalLine {
    if (debitMinor < 0 || creditMinor < 0 || (debitMinor > 0) == (creditMinor > 0)) {
      throw new LedgerException(
          Reason.INVALID_JOURNAL, "Each line needs either a debit or a credit above zero.");
    }
  }

  public static JournalLine debit(Account account, long amountMinor) {
    return new JournalLine(account.code(), account.currency(), amountMinor, 0);
  }

  public static JournalLine credit(Account account, long amountMinor) {
    return new JournalLine(account.code(), account.currency(), 0, amountMinor);
  }

  public long debitMinusCredit() {
    return debitMinor - creditMinor;
  }
}
