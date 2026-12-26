package com.example.merchant.domain.model;

import com.example.merchant.domain.exception.MerchantException;

/** Limits in minor units of the merchant's currency. */
public record MerchantLimits(long perTransactionMinor, long dailyMinor) {

  public MerchantLimits {
    if (perTransactionMinor <= 0 || dailyMinor < perTransactionMinor) {
      throw new MerchantException(
          MerchantException.Reason.INVALID_LIMITS,
          "The daily limit must be at least the per-transaction limit, and both must be positive.");
    }
  }
}
