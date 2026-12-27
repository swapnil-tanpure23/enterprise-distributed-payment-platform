package com.example.notification.domain.exception;

/** A request that breaks a rule. The reason's name is the error code of the API. */
public class NotificationException extends RuntimeException {

  public enum Reason {
    ENDPOINT_NOT_FOUND,
    DELIVERY_NOT_FOUND,
    URL_NOT_ALLOWED,
    DUPLICATE_ENDPOINT,
    TOO_MANY_ENDPOINTS,
    ENDPOINT_NOT_ACTIVE,
    VERIFICATION_FAILED,
    VERIFICATION_TOO_SOON,
    DELIVERY_PENDING
  }

  private final Reason reason;

  public NotificationException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
