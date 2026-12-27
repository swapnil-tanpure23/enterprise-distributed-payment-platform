package com.example.ledger.domain.model;

import com.example.ledger.domain.exception.LedgerException;
import com.example.ledger.domain.exception.LedgerException.Reason;
import com.example.platform.kernel.CurrencyCode;
import java.math.BigInteger;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A balanced set of entries for one movement of money. One that does not balance cannot exist.
 *
 * @param operationId the movement; it is posted at most once
 * @param paymentId null when the journal concerns no single payment
 * @param postedBy the service or person responsible
 */
public record Journal(
    UUID id,
    UUID operationId,
    Type type,
    UUID paymentId,
    String description,
    List<JournalLine> lines,
    String postedBy,
    Instant postedAt) {

  public enum Type {
    PAYMENT_CAPTURE,
    REFUND,
    /** Entered by a person to correct earlier journals, which are never changed. */
    ADJUSTMENT
  }

  public Journal {
    lines = List.copyOf(lines);
    if (lines.size() < 2) {
      throw new LedgerException(Reason.INVALID_JOURNAL, "A journal needs at least two lines.");
    }
    requireBalance(lines);
  }

  /** Whether both record the same thing, whoever posted them and when. */
  public boolean sameEntries(Journal other) {
    return type == other.type
        && Objects.equals(paymentId, other.paymentId)
        && description.equals(other.description)
        && lines.equals(other.lines);
  }

  /** Currencies are never netted against each other. */
  private static void requireBalance(List<JournalLine> lines) {
    var totals = new EnumMap<CurrencyCode, BigInteger>(CurrencyCode.class);
    for (JournalLine line : lines) {
      totals.merge(line.currency(), BigInteger.valueOf(line.debitMinusCredit()), BigInteger::add);
    }
    totals.forEach(
        (currency, difference) -> {
          if (difference.signum() != 0) {
            throw new LedgerException(
                Reason.JOURNAL_UNBALANCED,
                "Debits minus credits in " + currency + " are " + difference + " instead of 0.");
          }
        });
  }
}
