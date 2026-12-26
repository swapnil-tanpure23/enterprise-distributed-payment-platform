package com.example.ledger.domain.exception;

/** A posting that an accounting rule does not allow. */
public class LedgerException extends RuntimeException {

  public enum Reason {
    JOURNAL_UNBALANCED,
    INVALID_JOURNAL,
    ACCOUNT_NOT_FOUND,
    /** The operation was already posted, and differently. */
    OPERATION_CONFLICT
  }

  private final Reason reason;

  public LedgerException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
