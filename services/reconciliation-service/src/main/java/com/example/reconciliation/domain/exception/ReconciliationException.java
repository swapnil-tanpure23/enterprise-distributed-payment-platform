package com.example.reconciliation.domain.exception;

/** A request that reconciliation cannot fulfil. */
public class ReconciliationException extends RuntimeException {

  public enum Reason {
    FILE_NOT_FOUND,
    EXCEPTION_NOT_FOUND,
    ALREADY_CLOSED,
    /** The outcome is known, so there is nothing to resolve. */
    NOTHING_TO_RESOLVE,
    /** Rows that nobody could assign might be about this operation. */
    UNEXPLAINED_ROWS,
    /** Closing it would leave the payment without an outcome. */
    MUST_BE_RESOLVED
  }

  private final Reason reason;

  public ReconciliationException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
