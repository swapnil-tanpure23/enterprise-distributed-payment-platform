package com.example.platform.messaging;

/**
 * An event that breaks its contract. Retrying cannot help. Messages name the offending fields but
 * never their values, because they end up in logs and dead-letter headers.
 */
public class InvalidEventException extends RuntimeException {

  public InvalidEventException(String message) {
    super(message);
  }
}
