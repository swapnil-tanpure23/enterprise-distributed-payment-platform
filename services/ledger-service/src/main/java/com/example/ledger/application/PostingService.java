package com.example.ledger.application;

import com.example.ledger.domain.exception.LedgerException;
import com.example.ledger.domain.exception.LedgerException.Reason;
import com.example.ledger.domain.model.Account;
import com.example.ledger.domain.model.Journal;
import com.example.ledger.domain.model.JournalLine;
import com.example.ledger.domain.policy.PostingRules;
import com.example.ledger.domain.port.Accounts;
import com.example.ledger.domain.port.Balances;
import com.example.ledger.domain.port.Journals;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.UuidV7;
import com.example.platform.messaging.Inbox;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Posts journals. A journal, the balances it changes and its event commit together. */
@Service
public class PostingService {

  public record Capture(
      UUID operationId, UUID paymentId, UUID merchantId, long amountMinor, CurrencyCode currency) {}

  public enum Side {
    DEBIT,
    CREDIT
  }

  public record Entry(String accountCode, Side side, long amountMinor) {}

  private static final Logger LOG = LoggerFactory.getLogger(PostingService.class);
  private static final String CONSUMER = "posting";

  private final Accounts accounts;
  private final Journals journals;
  private final Balances balances;
  private final PostingEvents events;
  private final Inbox inbox;
  private final MeterRegistry meters;
  private final Clock clock;

  public PostingService(
      Accounts accounts,
      Journals journals,
      Balances balances,
      PostingEvents events,
      Inbox inbox,
      MeterRegistry meters,
      Clock clock) {
    this.accounts = accounts;
    this.journals = journals;
    this.balances = balances;
    this.events = events;
    this.inbox = inbox;
    this.meters = meters;
    this.clock = clock;
  }

  /** Records a captured payment. A repeated request is answered with the journal it already has. */
  @Transactional
  public void postCapture(UUID eventId, String requestedBy, Capture capture) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    accounts.open(PostingRules.merchantPayable(capture.merchantId(), capture.currency()));
    Journal journal =
        post(
            capture.operationId(),
            Journal.Type.PAYMENT_CAPTURE,
            capture.paymentId(),
            "Payment captured",
            PostingRules.capture(capture.merchantId(), capture.currency(), capture.amountMinor()),
            requestedBy);
    events.completed(journal, eventId);
  }

  /**
   * Posts what a person entered, to correct earlier journals. Repeating it returns the first one.
   */
  @Transactional
  public Journal postAdjustment(
      UUID operationId, UUID paymentId, String description, List<Entry> entries, String analyst) {
    Map<String, Account> known =
        accounts.find(entries.stream().map(Entry::accountCode).distinct().toList());
    List<JournalLine> lines = entries.stream().map(entry -> line(entry, known)).toList();
    return post(operationId, Journal.Type.ADJUSTMENT, paymentId, description, lines, analyst);
  }

  private Journal post(
      UUID operationId,
      Journal.Type type,
      UUID paymentId,
      String description,
      List<JournalLine> lines,
      String postedBy) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
    var journal =
        new Journal(
            UuidV7.generate(now), operationId, type, paymentId, description, lines, postedBy, now);
    if (journals.insert(journal)) {
      balances.apply(journal);
      count("posted");
      return journal;
    }
    Journal earlier = journals.findByOperation(operationId).orElseThrow();
    if (!earlier.sameEntries(journal)) {
      count("conflict");
      LOG.warn("Operation {} was already posted with other entries", operationId);
      throw new LedgerException(
          Reason.OPERATION_CONFLICT,
          "Operation " + operationId + " was already posted with other entries.");
    }
    count("duplicate");
    return earlier;
  }

  private static JournalLine line(Entry entry, Map<String, Account> known) {
    Account account = known.get(entry.accountCode());
    if (account == null) {
      throw new LedgerException(Reason.ACCOUNT_NOT_FOUND, "One of the accounts does not exist.");
    }
    return entry.side() == Side.DEBIT
        ? JournalLine.debit(account, entry.amountMinor())
        : JournalLine.credit(account, entry.amountMinor());
  }

  private void count(String result) {
    meters.counter("ledger.postings", "result", result).increment();
  }
}
