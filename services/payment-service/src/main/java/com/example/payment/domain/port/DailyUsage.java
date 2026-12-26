package com.example.payment.domain.port;

import com.example.payment.domain.model.Money;
import java.time.LocalDate;
import java.util.UUID;

/** Accepted payment volume per merchant and UTC day. */
public interface DailyUsage {

  /**
   * Atomically adds the amount, or returns false and changes nothing if it would pass the limit.
   */
  boolean tryReserve(UUID merchantId, LocalDate day, Money money, long limitMinor);

  /** Gives back what a cancelled payment had reserved. */
  void release(UUID merchantId, LocalDate day, Money money);
}
