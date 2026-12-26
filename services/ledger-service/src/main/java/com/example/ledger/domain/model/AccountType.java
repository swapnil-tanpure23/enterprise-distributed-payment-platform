package com.example.ledger.domain.model;

public enum AccountType {
  /** Owed to us, or owned by us. Debits increase it. */
  ASSET,
  /** Owed by us. Credits increase it. */
  LIABILITY;

  /** Turns debits minus credits into a balance that is positive when the account has grown. */
  public long balance(long debitsMinusCredits) {
    return this == ASSET ? debitsMinusCredits : Math.negateExact(debitsMinusCredits);
  }
}
