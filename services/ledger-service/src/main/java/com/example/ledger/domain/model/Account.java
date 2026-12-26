package com.example.ledger.domain.model;

import com.example.platform.kernel.CurrencyCode;
import java.util.UUID;

/**
 * An account, identified by its code.
 *
 * @param merchantId null for the platform's own accounts
 */
public record Account(
    String code, String name, AccountType type, UUID merchantId, CurrencyCode currency) {}
