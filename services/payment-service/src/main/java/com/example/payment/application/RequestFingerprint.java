package com.example.payment.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 over an operation and its parameters. It uses parsed values, so JSON whitespace and field
 * order do not matter, and includes the operation name, so one key cannot serve two operations.
 */
final class RequestFingerprint {

  private RequestFingerprint() {}

  static String of(String operation, Object... parameters) {
    StringBuilder canonical = new StringBuilder();
    append(canonical, operation);
    for (Object parameter : parameters) {
      append(canonical, parameter);
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every JDK provides SHA-256", e);
    }
  }

  /** Length-prefixes each value so that ("ab","c") and ("a","bc") differ, as do null and "". */
  private static void append(StringBuilder out, Object value) {
    if (value == null) {
      out.append("-;");
    } else {
      String text = value.toString();
      out.append(text.length()).append(':').append(text).append(';');
    }
  }
}
