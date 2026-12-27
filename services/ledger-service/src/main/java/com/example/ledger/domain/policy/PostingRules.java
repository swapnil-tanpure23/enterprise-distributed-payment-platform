package com.example.ledger.domain.policy;

import com.example.ledger.domain.model.Account;
import com.example.ledger.domain.model.AccountType;
import com.example.ledger.domain.model.JournalLine;
import com.example.platform.kernel.CurrencyCode;
import java.util.List;
import java.util.UUID;

/**
 * Which accounts each kind of movement touches. Other services say what happened and never which
 * accounts to use. An illustration, not reviewed accounting policy.
 */
public final class PostingRules {

  private PostingRules() {}

  /** What the processor has collected and still has to pay out to us. */
  public static Account processorClearing(CurrencyCode currency) {
    return new Account(
        "PROCESSOR_CLEARING:" + currency,
        "Owed to us by the processor, " + currency,
        AccountType.ASSET,
        null,
        currency);
  }

  /** What we owe a merchant. */
  public static Account merchantPayable(UUID merchantId, CurrencyCode currency) {
    return new Account(
        "MERCHANT_PAYABLE:" + currency + ":" + merchantId,
        "Owed by us to the merchant, " + currency,
        AccountType.LIABILITY,
        merchantId,
        currency);
  }

  /** The processor now owes us the money, and we owe it to the merchant. There are no fees. */
  public static List<JournalLine> capture(
      UUID merchantId, CurrencyCode currency, long amountMinor) {
    return List.of(
        JournalLine.debit(processorClearing(currency), amountMinor),
        JournalLine.credit(merchantPayable(merchantId, currency), amountMinor));
  }

  /** The processor pays the customer back out of what it owes us, and we owe the merchant less. */
  public static List<JournalLine> refund(UUID merchantId, CurrencyCode currency, long amountMinor) {
    return List.of(
        JournalLine.debit(merchantPayable(merchantId, currency), amountMinor),
        JournalLine.credit(processorClearing(currency), amountMinor));
  }
}
