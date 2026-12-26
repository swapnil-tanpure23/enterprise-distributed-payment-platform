package com.example.payment.application;

import com.example.platform.kernel.CurrencyCode;
import java.util.UUID;

/** What Payment Service needs to know about an authenticated merchant. */
public record MerchantProfile(
    UUID id,
    boolean active,
    CurrencyCode currency,
    long perTransactionLimitMinor,
    long dailyLimitMinor) {}
