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

  /** Money that another service has seen move. */
  public record Movement(
      Journal.Type postingType,
      UUID operationId,
      UUID paymentId,
      UUID merchantId,
      long amountMinor,
      CurrencyCode currency) {}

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

  /**
   * Records a captured payment or a refund. A repeated request is answered with the journal it
   * already has.
   */
  @Transactional
  public void postMovement(UUID eventId, String requestedBy, Movement movement) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    accounts.open(PostingRules.merchantPayable(movement.merchantId(), movement.currency()));
    Journal journal =
        post(
            movement.operationId(),
            movement.postingType(),
            movement.paymentId(),
            description(movement),
            lines(movement),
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

  private static String description(Movement movement) {
    return movement.postingType() == Journal.Type.REFUND ? "Payment refunded" : "Payment captured";
  }

  private static List<JournalLine> lines(Movement m) {
    return switch (m.postingType()) {
      case PAYMENT_CAPTURE -> PostingRules.capture(m.merchantId(), m.currency(), m.amountMinor());
      case REFUND -> PostingRules.refund(m.merchantId(), m.currency(), m.amountMinor());
      case ADJUSTMENT -> throw new IllegalArgumentException("Only a person may post adjustments");
    };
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
