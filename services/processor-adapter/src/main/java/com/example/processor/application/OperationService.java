package com.example.processor.application;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.BackgroundWork;
import com.example.platform.messaging.Inbox;
import com.example.processor.application.OperationStore.Claimed;
import com.example.processor.application.OperationStore.Finished;
import com.example.processor.application.OperationStore.NewOperation;
import com.example.processor.domain.model.Operation;
import com.example.processor.domain.model.OperationStatus;
import com.example.processor.domain.port.PaymentProvider;
import com.example.processor.domain.port.PaymentProvider.Ambiguous;
import com.example.processor.domain.port.PaymentProvider.Executed;
import com.example.processor.domain.port.PaymentProvider.NotExecuted;
import com.example.processor.domain.port.PaymentProvider.NotFound;
import com.example.processor.domain.port.PaymentProvider.Result;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes each charge and refund at most once.
 *
 * <p>No transaction is open while the provider is called: a claim is saved first, and the result in
 * a second transaction. Once an operation may have happened, it is UNKNOWN and is only submitted
 * again after the provider said it does not know it, and then under the same key.
 */
@Service
public class OperationService {

  private static final Logger LOG = LoggerFactory.getLogger(OperationService.class);
  private static final String CONSUMER = "operations";

  private final OperationStore operations;
  private final OperationEvents events;
  private final PaymentProvider provider;
  private final Inbox inbox;
  private final BackgroundWork background;
  private final TransactionTemplate transactions;
  private final OperationProperties properties;

  public OperationService(
      OperationStore operations,
      OperationEvents events,
      PaymentProvider provider,
      Inbox inbox,
      BackgroundWork background,
      TransactionTemplate transactions,
      OperationProperties properties) {
    this.operations = operations;
    this.events = events;
    this.provider = provider;
    this.inbox = inbox;
    this.background = background;
    this.transactions = transactions;
    this.properties = properties;
  }

  /**
   * Accepts an operation for execution. A repeated request gets the known result, if there is one.
   */
  @Transactional
  public void request(UUID eventId, Operation operation) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    boolean added =
        operations.insert(
            new NewOperation(
                operation,
                provider.name(),
                CorrelationId.current(),
                background.currentTrace(),
                eventId));
    if (!added) {
      operations
          .findFinished(operation.operationId())
          .ifPresent(result -> events.completed(result, eventId));
    }
  }

  public List<Claimed> claim(int limit) {
    return operations.claim(limit, properties.lease());
  }

  /** Makes one attempt at a claimed operation and saves what came of it. */
  public void execute(Claimed claim) {
    background.run(
        "provider operation",
        claim.correlationId(),
        claim.traceparent(),
        () -> {
          Result result = attempt(claim);
          boolean saved = Boolean.TRUE.equals(transactions.execute(tx -> save(claim, result)));
          if (!saved) {
            LOG.warn(
                "Operation {} was taken over by another worker", claim.operation().operationId());
          }
        });
  }

  private Result attempt(Claimed claim) {
    if (claim.status() == OperationStatus.IN_FLIGHT) {
      return provider.submit(claim.operation());
    }
    Result found = provider.lookUp(claim.operation());
    // Not blind: the provider does not know the key, and would recognise it if the first request
    // turned up after all.
    return found instanceof NotFound ? provider.submit(claim.operation()) : found;
  }

  private boolean save(Claimed claim, Result result) {
    return switch (result) {
      case Executed e ->
          finish(
              claim,
              e.successful() ? success(claim.operation()) : OperationStatus.DECLINED,
              e.reference(),
              e.code());
      case NotExecuted n when claim.status() == OperationStatus.IN_FLIGHT ->
          claim.attempt() < properties.maxSubmissions()
              ? retry(claim, OperationStatus.REQUESTED, claim.attempt(), n.code())
              : finish(claim, OperationStatus.FAILED, null, "PROVIDER_UNAVAILABLE");
      // An earlier attempt may still have worked, whatever became of this one.
      case NotExecuted n -> stillUnknown(claim, n.code());
      case Ambiguous a -> stillUnknown(claim, a.reason());
      case NotFound n -> throw new IllegalStateException("A submission cannot be not found");
    };
  }

  private static OperationStatus success(Operation operation) {
    return switch (operation.operationType()) {
      case CHARGE -> OperationStatus.CAPTURED;
      case REFUND -> OperationStatus.REFUNDED;
    };
  }

  private boolean stillUnknown(Claimed claim, String reason) {
    boolean firstTime = claim.status() == OperationStatus.IN_FLIGHT;
    if (!firstTime && claim.attempt() >= properties.maxLookups()) {
      return finish(claim, OperationStatus.UNRESOLVED, null, "OUTCOME_UNRESOLVED");
    }
    if (!retry(claim, OperationStatus.UNKNOWN, firstTime ? 1 : claim.attempt(), reason)) {
      return false;
    }
    if (!claim.unknownReported()) {
      events.outcomeUnknown(claim);
    }
    return true;
  }

  private boolean retry(Claimed claim, OperationStatus status, int attempt, String reason) {
    Duration delay = backoff(attempt);
    LOG.warn(
        "Operation {} is {} after attempt {}, next try in {} ms: {}",
        claim.operation().operationId(),
        status,
        claim.attempt(),
        delay.toMillis(),
        reason);
    return operations.retryLater(claim, status, delay);
  }

  private boolean finish(Claimed claim, OperationStatus status, String reference, String code) {
    if (!operations.finish(claim, status, reference, code)) {
      return false;
    }
    Operation operation = claim.operation();
    events.completed(
        new Finished(
            operation.operationId(),
            operation.paymentId(),
            operation.operationType(),
            status,
            reference,
            code,
            claim.version()),
        claim.requestedByEvent());
    LOG.info("Operation {} finished as {} ({})", operation.operationId(), status, code);
    return true;
  }

  /** Doubles up to the maximum, with jitter so that retries do not come in waves. */
  private Duration backoff(int attempt) {
    long doubled = properties.initialBackoff().toMillis() << Math.min(attempt - 1, 20);
    long ceiling = Math.min(properties.maxBackoff().toMillis(), doubled);
    return Duration.ofMillis(ThreadLocalRandom.current().nextLong(ceiling / 2, ceiling + 1));
  }
}
