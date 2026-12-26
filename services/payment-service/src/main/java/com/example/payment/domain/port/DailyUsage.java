package com.example.payment.domain.port;

import com.example.payment.domain.model.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

/** Accepted payment volume per merchant and UTC day. */
public interface DailyUsage {

  /**
   * Atomically adds the amount, or returns false and changes nothing if it would pass the limit.
   */
  boolean tryReserve(UUID merchantId, LocalDate day, Money money, long limitMinor);

  static LocalDate dayOf(Instant instant) {
    return LocalDate.ofInstant(instant, ZoneOffset.UTC);
  }

  /** Gives back what a cancelled or declined payment had reserved. */
  void release(UUID merchantId, LocalDate day, Money money);
}
