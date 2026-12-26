package com.example.payment.domain.model;

import com.example.platform.kernel.CurrencyCode;
import java.util.Objects;

/** A positive amount in integer minor units, such as paise for INR. */
public record Money(long amountMinor, CurrencyCode currency) {

  public Money {
    Objects.requireNonNull(currency, "currency");
    if (amountMinor <= 0) {
      throw new IllegalArgumentException("amountMinor must be positive");
    }
  }
}
