package com.example.payment.adapter.inbound.rest;

import com.example.payment.domain.port.PaymentRepository.Cursor;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque page cursors. They need no signature: a forged one only moves the caller around within
 * their own payments.
 */
final class CursorCodec {

  static class InvalidCursorException extends RuntimeException {
    InvalidCursorException(Throwable cause) {
      super("Unreadable cursor", cause);
    }
  }

  private CursorCodec() {}

  static String encode(Cursor cursor) {
    String text = cursor.createdAt() + "|" + cursor.id();
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }

  static Cursor decode(String encoded) {
    try {
      String text = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
      int separator = text.indexOf('|');
      return new Cursor(
          Instant.parse(text.substring(0, separator)),
          UUID.fromString(text.substring(separator + 1)));
    } catch (RuntimeException e) {
      throw new InvalidCursorException(e);
    }
  }
}
