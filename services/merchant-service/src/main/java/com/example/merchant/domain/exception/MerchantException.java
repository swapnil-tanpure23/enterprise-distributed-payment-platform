package com.example.merchant.domain.exception;

/** A request that a merchant business rule does not allow. */
public class MerchantException extends RuntimeException {

  public enum Reason {
    MERCHANT_NOT_FOUND,
    CREDENTIAL_NOT_FOUND,
    CREDENTIAL_NOT_ACTIVE,
    DUPLICATE_EXTERNAL_REFERENCE,
    INVALID_LIMITS
  }

  private final Reason reason;

  public MerchantException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
