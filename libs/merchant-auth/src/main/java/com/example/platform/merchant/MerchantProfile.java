package com.example.platform.merchant;

import com.example.platform.kernel.CurrencyCode;
import java.util.UUID;

/**
 * An authenticated merchant.
 *
 * @param keyPrefix the public part of the API key used, which says who acted
 */
public record MerchantProfile(
    UUID id,
    String keyPrefix,
    boolean active,
    CurrencyCode currency,
    long perTransactionLimitMinor,
    long dailyLimitMinor) {}
