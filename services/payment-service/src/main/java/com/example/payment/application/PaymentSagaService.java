package com.example.payment.application;

import com.example.payment.application.SagaStore.Saga;
import com.example.payment.application.SagaStore.Step;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.PaymentStatus;
import com.example.payment.domain.port.DailyUsage;
import com.example.payment.domain.port.PaymentRepository;
import com.example.platform.kernel.UuidV7;
import com.example.platform.messaging.Inbox;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes each payment through risk evaluation, the provider and the ledger.
 *
 * <p>All progress is in the database. Every step is one transaction that records the answer, moves
 * the payment and stores the next request, so a restart at any point loses nothing. Answers can
 * arrive twice, late or after a cancellation: an answer that no longer matters is ignored, and one
 * that contradicts a settled payment fails, which dead-letters it for a person to look at.
 */
@Service
public class PaymentSagaService {

  public enum RiskDecision {
    APPROVE,
    REVIEW,
    DECLINE
  }

  public enum Outcome {
    CAPTURED,
    DECLINED,
    FAILED,
    UNRESOLVED
  }

  /** {@code providerReference} is null when the provider never gave one. */
  public record OperationResult(
      UUID operationId,
      UUID paymentId,
      Outcome outcome,
      String providerReference,
      String providerResponseCode) {}

  private static final Logger LOG = LoggerFactory.getLogger(PaymentSagaService.class);
  private static final String CONSUMER = "saga";

  private final PaymentRepository payments;
  private final SagaStore sagas;
  private final PaymentEvents events;
  private final DailyUsage dailyUsage;
  private final Inbox inbox;
  private final SagaProperties properties;
  private final Clock clock;

  public PaymentSagaService(
      PaymentRepository payments,
      SagaStore sagas,
      PaymentEvents events,
      DailyUsage dailyUsage,
      Inbox inbox,
      SagaProperties properties,
      Clock clock) {
    this.payments = payments;
    this.sagas = sagas;
    this.events = events;
    this.dailyUsage = dailyUsage;
    this.inbox = inbox;
    this.properties = properties;
    this.clock = clock;
  }

  /** Starts the saga of a payment inserted in the same transaction. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void start(Payment payment) {
    Instant now = now();
    sagas.insert(waiting(payment.id(), Step.RISK_EVALUATION, null, 1, now), now);
    events.requestRiskEvaluation(payment);
  }

  /** Ends the saga of a payment cancelled in the same transaction. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void cancelled(Payment payment) {
    finish(payment, Step.DONE, now());
  }

  @Transactional
  public void riskEvaluated(UUID eventId, UUID paymentId, RiskDecision decision) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    Payment payment = lock(paymentId);
    if (payment.status() != PaymentStatus.PENDING_RISK) {
      ignore("risk decision " + decision, payment);
      return;
    }
    Instant now = now();
    switch (decision) {
      case APPROVE -> charge(payment, eventId, now);
      case DECLINE -> declineByRisk(payment, eventId, now);
      case REVIEW -> {
        payment.holdForReview(now);
        payments.update(payment);
        finish(payment, Step.RISK_REVIEW, now);
      }
    }
  }

  @Transactional
  public void riskReviewed(UUID eventId, UUID paymentId, boolean approved) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    Payment payment = lock(paymentId);
    if (payment.status() != PaymentStatus.PENDING_REVIEW) {
      ignore("risk review", payment);
    } else if (approved) {
      charge(payment, eventId, now());
    } else {
      declineByRisk(payment, eventId, now());
    }
  }

  @Transactional
  public void providerOutcomeUnknown(UUID eventId, UUID paymentId, UUID operationId) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    Payment payment = lock(paymentId);
    checkOperation(paymentId, operationId);
    if (payment.status() != PaymentStatus.PENDING_PROCESSOR) {
      ignore("unknown outcome", payment);
      return;
    }
    payment.providerOutcomeUnknown(now());
    payments.update(payment); // The adapter is finding out. Keep expecting its answer.
  }

  @Transactional
  public void operationCompleted(UUID eventId, OperationResult result) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    Payment payment = lock(result.paymentId());
    checkOperation(result.paymentId(), result.operationId());
    if (alreadyApplied(payment, result.outcome())) {
      ignore("repeated outcome " + result.outcome(), payment);
      return;
    }
    Instant now = now();
    switch (result.outcome()) {
      case CAPTURED -> {
        payment.capture(result.providerReference(), now);
        payments.update(payment);
        UUID operationId = result.operationId();
        sagas.update(waiting(payment.id(), Step.LEDGER_POSTING, operationId, 1, now), now);
        events.requestLedgerPosting(payment, operationId, eventId);
        events.statusChanged(payment, eventId);
      }
      case DECLINED, FAILED -> {
        payment.declineByProvider(result.providerReference(), result.providerResponseCode(), now);
        payments.update(payment);
        releaseDailyUsage(payment);
        finish(payment, Step.DONE, now);
        events.statusChanged(payment, eventId);
      }
      case UNRESOLVED -> {
        payment.requireManualReview(now);
        payments.update(payment);
        finish(payment, Step.MANUAL_RESOLUTION, now);
        events.statusChanged(payment, eventId);
      }
    }
  }

  /** The payment has been captured all along. Only now does the platform's own record agree. */
  @Transactional
  public void ledgerPosted(UUID eventId, UUID paymentId, UUID operationId) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    Payment payment = lock(paymentId);
    checkOperation(paymentId, operationId);
    switch (saga(paymentId).step()) {
      case LEDGER_POSTING -> finish(payment, Step.DONE, now());
      case DONE -> ignore("repeated ledger posting", payment);
      default ->
          throw new IllegalStateException(
              "The ledger posted payment " + paymentId + ", which is not captured");
    }
  }

  @Transactional(readOnly = true)
  public List<UUID> overdue(int limit) {
    return sagas.overdue(now(), limit);
  }

  /** Asks again for an overdue answer. Safe to repeat: receivers recognise the payment. */
  @Transactional
  public void askAgain(UUID paymentId) {
    Payment payment = lock(paymentId);
    Saga saga = saga(paymentId);
    Instant now = now();
    if (saga.nextRequestAt() == null || saga.nextRequestAt().isAfter(now)) {
      return; // Answered, or asked by another instance, in the meantime.
    }
    switch (saga.step()) {
      case RISK_EVALUATION -> events.requestRiskEvaluation(payment);
      case PROVIDER_OPERATION -> events.requestCharge(payment, saga.operationId(), null);
      case LEDGER_POSTING -> events.requestLedgerPosting(payment, saga.operationId(), null);
      default -> throw new IllegalStateException("Nothing to ask for in step " + saga.step());
    }
    int requests = saga.requestsSent() + 1;
    sagas.update(waiting(paymentId, saga.step(), saga.operationId(), requests, now), now);
    LOG.warn("Payment {} got no answer in step {}. Request {}.", paymentId, saga.step(), requests);
  }

  private void charge(Payment payment, UUID cause, Instant now) {
    payment.approveRisk(now);
    payments.update(payment);
    UUID operationId = UuidV7.generate(now);
    sagas.update(waiting(payment.id(), Step.PROVIDER_OPERATION, operationId, 1, now), now);
    events.requestCharge(payment, operationId, cause);
  }

  private void declineByRisk(Payment payment, UUID cause, Instant now) {
    payment.declineByRisk(now);
    payments.update(payment);
    releaseDailyUsage(payment);
    finish(payment, Step.DONE, now);
    events.statusChanged(payment, cause);
  }

  /** Declined money never moved, so it does not count towards the merchant's day. */
  private void releaseDailyUsage(Payment payment) {
    var d = payment.details();
    dailyUsage.release(d.merchantId(), DailyUsage.dayOf(d.createdAt()), d.money());
  }

  private Saga waiting(UUID paymentId, Step step, UUID operationId, int requests, Instant now) {
    return new Saga(
        paymentId, step, operationId, requests, now.plus(properties.waitAfter(requests)));
  }

  /** Moves to a step in which no other service owes an answer. */
  private void finish(Payment payment, Step step, Instant now) {
    Saga saga = saga(payment.id());
    sagas.update(new Saga(payment.id(), step, saga.operationId(), saga.requestsSent(), null), now);
  }

  private void checkOperation(UUID paymentId, UUID operationId) {
    if (!operationId.equals(saga(paymentId).operationId())) {
      throw new IllegalStateException(
          "Operation " + operationId + " does not belong to payment " + paymentId);
    }
  }

  private static boolean alreadyApplied(Payment payment, Outcome outcome) {
    return switch (outcome) {
      case CAPTURED -> payment.status() == PaymentStatus.CAPTURED;
      case DECLINED, FAILED -> payment.status() == PaymentStatus.DECLINED;
      case UNRESOLVED -> payment.status() == PaymentStatus.FAILED_REQUIRES_REVIEW;
    };
  }

  private static void ignore(String answer, Payment payment) {
    LOG.info("Ignoring {} for payment {} in {}", answer, payment.id(), payment.status());
  }

  private Payment lock(UUID paymentId) {
    return payments
        .findForUpdate(paymentId)
        .orElseThrow(() -> new IllegalStateException("Unknown payment " + paymentId));
  }

  private Saga saga(UUID paymentId) {
    return sagas
        .find(paymentId)
        .orElseThrow(() -> new IllegalStateException("Payment " + paymentId + " has no saga"));
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }
}
