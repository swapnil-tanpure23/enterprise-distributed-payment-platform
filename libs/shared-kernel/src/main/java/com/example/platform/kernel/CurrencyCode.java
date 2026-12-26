package com.example.platform.kernel;

import java.util.Arrays;
import java.util.Optional;

/**
 * Supported ISO 4217 currencies. A controlled enum rather than {@link java.util.Currency}: adding a
 * currency is a product decision, not something a JDK upgrade should change.
 */
public enum CurrencyCode {
  INR(2),
  USD(2),
  EUR(2),
  GBP(2),
  JPY(0);

  private final int exponent;

  CurrencyCode(int exponent) {
    this.exponent = exponent;
  }

  /** Number of decimal digits between the major and minor unit. */
  public int exponent() {
    return exponent;
  }

  public static Optional<CurrencyCode> parse(String code) {
    return Arrays.stream(values()).filter(c -> c.name().equals(code)).findFirst();
  }
}
