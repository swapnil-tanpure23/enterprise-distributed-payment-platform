package com.example.risk.domain.exception;

/** A request that a risk business rule does not allow. */
public class RiskException extends RuntimeException {

  public enum Reason {
    REVIEW_NOT_FOUND,
    REVIEW_ALREADY_DECIDED,
    MERCHANT_NOT_FOUND
  }

  private final Reason reason;

  public RiskException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
