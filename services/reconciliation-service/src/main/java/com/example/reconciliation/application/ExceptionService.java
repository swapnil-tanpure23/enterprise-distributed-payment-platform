package com.example.reconciliation.application;

import com.example.reconciliation.application.ExceptionQueue.Entry;
import com.example.reconciliation.application.ExceptionQueue.Status;
import com.example.reconciliation.domain.exception.ReconciliationException;
import com.example.reconciliation.domain.exception.ReconciliationException.Reason;
import com.example.reconciliation.domain.model.Operation;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Lets finance analysts work off the exceptions. */
@Service
public class ExceptionService {

  private final ExceptionQueue queue;
  private final Settlements settlements;
  private final MatchingService matching;
  private final Resolutions resolutions;
  private final ReconciliationProperties properties;
  private final Clock clock;

  public ExceptionService(
      ExceptionQueue queue,
      Settlements settlements,
      MatchingService matching,
      Resolutions resolutions,
      ReconciliationProperties properties,
      Clock clock) {
    this.queue = queue;
    this.settlements = settlements;
    this.matching = matching;
    this.resolutions = resolutions;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Accepts the provider's files as the answer to what became of an unresolved operation: it
   * succeeded if they list it, and never happened if they do not. The exception closes by itself
   * once the Processor Adapter has recorded that. Until then this can be repeated.
   */
  @Transactional
  public Entry resolve(long id, String analyst, String note) {
    Entry entry = notClosed(id);
    if (!entry.resolvable()) {
      throw new ReconciliationException(
          Reason.NOTHING_TO_RESOLVE,
          "Only an operation with an unknown outcome can be resolved. Investigate and close this.");
    }
    Operation operation = entry.operation();
    if (entry.row() == null) {
      // Declaring that something never happened needs more care than confirming that it did.
      if (settlements.hasUnexplainedRows(operation, properties.clockTolerance())) {
        throw new ReconciliationException(
            Reason.UNEXPLAINED_ROWS,
            "Close the INVALID_ROW and MISSING_INTERNAL exceptions from the same time first."
                + " One of them could be this operation.");
      }
      resolutions.request(operation, Operation.Outcome.FAILED, null);
    } else {
      resolutions.request(operation, operation.success(), entry.row().providerReference());
    }
    queue.decide(id, Status.RESOLVING, "RESOLVE", analyst, note, now());
    return find(id);
  }

  /**
   * For differences that were settled elsewhere, for example with the provider. If a corrected row
   * has already arrived, it takes the place of a closed mismatch.
   */
  @Transactional
  public Entry close(long id, String analyst, String note) {
    Entry entry = notClosed(id);
    if (entry.resolvable()) {
      throw new ReconciliationException(
          Reason.MUST_BE_RESOLVED, "The payment or refund still needs an outcome. Resolve this.");
    }
    queue.decide(id, Status.CLOSED, "CLOSE", analyst, note, now());
    if (entry.operation() != null) {
      matching.compare(entry.operation());
    }
    return find(id);
  }

  @Transactional(readOnly = true)
  public Entry find(long id) {
    return queue
        .find(id)
        .orElseThrow(
            () ->
                new ReconciliationException(
                    Reason.EXCEPTION_NOT_FOUND, "No such exception exists."));
  }

  private Entry notClosed(long id) {
    settlements.lock();
    Entry entry = find(id);
    if (entry.status() == Status.CLOSED) {
      throw new ReconciliationException(Reason.ALREADY_CLOSED, "This exception is closed.");
    }
    return entry;
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }
}
