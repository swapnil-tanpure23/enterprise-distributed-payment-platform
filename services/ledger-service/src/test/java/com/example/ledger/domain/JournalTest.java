package com.example.ledger.domain;

import static com.example.ledger.domain.exception.LedgerException.Reason.INVALID_JOURNAL;
import static com.example.ledger.domain.exception.LedgerException.Reason.JOURNAL_UNBALANCED;
import static com.example.platform.kernel.CurrencyCode.INR;
import static com.example.platform.kernel.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.example.ledger.domain.exception.LedgerException;
import com.example.ledger.domain.model.AccountType;
import com.example.ledger.domain.model.Journal;
import com.example.ledger.domain.model.JournalLine;
import com.example.ledger.domain.policy.PostingRules;
import com.example.platform.kernel.CurrencyCode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JournalTest {

  @Test
  void captureOwesTheMerchantWhatTheProcessorOwesUs() {
    UUID merchant = UUID.randomUUID();

    Journal journal = journal(PostingRules.capture(merchant, INR, 12_550));

    assertThat(journal.lines())
        .containsExactly(
            new JournalLine("PROCESSOR_CLEARING:INR", INR, 12_550, 0),
            new JournalLine("MERCHANT_PAYABLE:INR:" + merchant, INR, 0, 12_550));
  }

  @Test
  void severalLinesMayBalanceTogether() {
    journal(List.of(debit(INR, 100), credit(INR, 70), credit(INR, 30)));
  }

  @Test
  void unbalancedJournalIsRefused() {
    assertThat(refusal(List.of(debit(INR, 100), credit(INR, 99)))).isEqualTo(JOURNAL_UNBALANCED);
  }

  @Test
  void currenciesAreNotNettedAgainstEachOther() {
    assertThat(refusal(List.of(debit(INR, 100), credit(USD, 100)))).isEqualTo(JOURNAL_UNBALANCED);
  }

  @Test
  void hugeAmountsCannotWrapAroundIntoBalance() {
    // Added up as 64-bit numbers, these give exactly 0.
    var lines = List.of(debit(INR, Long.MAX_VALUE), debit(INR, Long.MAX_VALUE), debit(INR, 2));

    assertThat(refusal(lines)).isEqualTo(JOURNAL_UNBALANCED);
  }

  @Test
  void journalNeedsTwoLines() {
    assertThat(refusal(List.of())).isEqualTo(INVALID_JOURNAL);
    assertThat(refusal(List.of(debit(INR, 100)))).isEqualTo(INVALID_JOURNAL);
  }

  @ParameterizedTest
  @CsvSource({"0,0", "5,5", "-1,0", "0,-1", "-1,5"})
  void lineIsEitherADebitOrACredit(long debit, long credit) {
    var refused =
        catchThrowableOfType(
            LedgerException.class, () -> new JournalLine("account", INR, debit, credit));
    assertThat(refused.reason()).isEqualTo(INVALID_JOURNAL);
  }

  @Test
  void balanceIsPositiveWhenAnAccountHasGrown() {
    assertThat(AccountType.ASSET.balance(5)).isEqualTo(5);
    assertThat(AccountType.LIABILITY.balance(-5)).isEqualTo(5);
  }

  private static LedgerException.Reason refusal(List<JournalLine> lines) {
    return catchThrowableOfType(LedgerException.class, () -> journal(lines)).reason();
  }

  private static JournalLine debit(CurrencyCode currency, long amount) {
    return new JournalLine("a", currency, amount, 0);
  }

  private static JournalLine credit(CurrencyCode currency, long amount) {
    return new JournalLine("b", currency, 0, amount);
  }

  private static Journal journal(List<JournalLine> lines) {
    return new Journal(
        UUID.randomUUID(),
        UUID.randomUUID(),
        Journal.Type.ADJUSTMENT,
        null,
        "Test",
        lines,
        "test",
        Instant.EPOCH);
  }
}
