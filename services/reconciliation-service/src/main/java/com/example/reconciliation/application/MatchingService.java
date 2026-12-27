package com.example.reconciliation.application;

import com.example.platform.messaging.Inbox;
import com.example.reconciliation.application.Settlements.Candidate;
import com.example.reconciliation.application.Settlements.Judged;
import com.example.reconciliation.domain.exception.ReconciliationException;
import com.example.reconciliation.domain.exception.ReconciliationException.Reason;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.policy.MatchingPolicy;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Compares rows with operations whenever either side changes, so it does not matter which of them
 * arrives first. Doing it again changes nothing.
 */
@Service
public class MatchingService {

  static final int BATCH = 1000;
  private static final String CONSUMER = "operations";

  private final Settlements settlements;
  private final Inbox inbox;
  private final ReconciliationProperties properties;

  public MatchingService(
      Settlements settlements, Inbox inbox, ReconciliationProperties properties) {
    this.settlements = settlements;
    this.inbox = inbox;
    this.properties = properties;
  }

  /** Our side has learnt how an operation ended. */
  @Transactional
  public void operationCompleted(UUID eventId, Operation operation) {
    settlements.lock();
    if (!inbox.markProcessed(CONSUMER, eventId) || !settlements.store(operation)) {
      return;
    }
    compare(operation);
  }

  /** The caller holds the lock. */
  @Transactional(propagation = Propagation.MANDATORY)
  void compare(Operation operation) {
    judge(settlements.candidates(operation));
    settlements.updateOperations(operation.id(), null, properties.clockTolerance());
  }

  /** Compares a stored file again, for example after a correction of the rules. */
  @Transactional
  public void reprocess(UUID fileId) {
    settlements.lock();
    if (!settlements.isImported(fileId)) {
      throw new ReconciliationException(Reason.FILE_NOT_FOUND, "No such file was imported.");
    }
    match(fileId);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  void match(UUID fileId) {
    int last = 0;
    List<Candidate> batch;
    while (!(batch = settlements.candidates(fileId, last, BATCH)).isEmpty()) {
      judge(batch);
      last = batch.getLast().line();
    }
    settlements.updateOperations(null, fileId, properties.clockTolerance());
  }

  private void judge(List<Candidate> candidates) {
    settlements.save(
        candidates.stream()
            .map(
                c ->
                    new Judged(
                        c.rowId(),
                        MatchingPolicy.classify(
                            c.row(), c.operation(), c.earlier(), properties.clockTolerance()),
                        c.operation() == null ? null : c.operation().id()))
            .toList());
  }
}
