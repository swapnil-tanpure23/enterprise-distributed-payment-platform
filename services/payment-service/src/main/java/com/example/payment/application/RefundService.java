package com.example.payment.application;

import com.example.payment.application.IdempotencyStore.Entry;
import com.example.payment.application.RefundStore.Progress;
import com.example.payment.application.RefundStore.Stored;
import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.model.Money;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.Refund;
import com.example.payment.domain.model.RefundReason;
import com.example.payment.domain.model.RefundStatus;
import com.example.payment.domain.port.PaymentRepository;
import com.example.platform.kernel.UuidV7;
import com.example.platform.merchant.MerchantProfile;
import com.example.platform.messaging.Inbox;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes each refund through the provider and the ledger, by the same rules as {@link
 * PaymentSagaService}: one transaction per step, repeats are ignored, contradictions are
 * dead-lettered.
 *
 * <p>Everything here first locks the payment, so the refunds of one payment take turns and see each
 * other's amounts.
 */
@Service
public class RefundService {

  public enum Outcome {
    REFUNDED,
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

  private static final Logger LOG = LoggerFactory.getLogger(RefundService.class);
  private static final String CONSUMER = "refunds";
  private static final int ACCEPTED = 202;
  private static final int LIST_LIMIT = 100;

  private final PaymentRepository payments;
  private final RefundStore refunds;
  private final IdempotencyStore idempotency;
  private final PaymentEvents events;
  private final Inbox inbox;
  private final SagaProperties properties;
  private final Clock clock;

  public RefundService(
      PaymentRepository payments,
      RefundStore refunds,
      IdempotencyStore idempotency,
      PaymentEvents events,
      Inbox inbox,
      SagaProperties properties,
      Clock clock) {
    this.payments = payments;
    this.refunds = refunds;
    this.idempotency = idempotency;
    this.events = events;
    this.inbox = inbox;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Accepts a refund at most once per idempotency key. A suspended merchant may still refund, so
   * that its customers can get their money back.
   */
  @Transactional
  public CommandResult<RefundView> create(
      MerchantProfile merchant,
      UUID paymentId,
      long amountMinor,
      RefundReason reason,
      String idempotencyKey) {
    Instant now = now();
    Payment payment =
        payments
            .findForUpdate(merchant.id(), paymentId)
            .orElseThrow(PaymentQueryService::paymentNotFound);
    String fingerprint = RequestFingerprint.of("create-refund", paymentId, amountMinor, reason);
    // The row lock makes a concurrent retry wait here until the first attempt has committed.
    var earlier = idempotency.replay(merchant.id(), idempotencyKey, fingerprint, RefundView.class);
    if (earlier.isPresent()) {
      return earlier.get();
    }
    payment.reserveRefund(amountMinor, now);
    payments.update(payment);
    Refund refund =
        Refund.request(
            new Refund.Details(
                UuidV7.generate(now),
                paymentId,
                merchant.id(),
                new Money(amountMinor, payment.details().money().currency()),
                reason,
                merchant.keyPrefix(),
                now));
    refunds.insert(refund, waiting(1, now));
    events.requestRefund(refund, payment);
    RefundView view = RefundView.of(refund);
    if (!idempotency.tryInsert(
        new Entry(merchant.id(), idempotencyKey, fingerprint, refund.id(), ACCEPTED, view), now)) {
      // Claimed meanwhile by an operation on another payment.
      throw PaymentCommandService.keyReused();
    }
    return new CommandResult<>(view, ACCEPTED, false);
  }

  @Transactional(readOnly = true)
  public RefundView get(UUID merchantId, UUID paymentId, UUID refundId) {
    return refunds
        .find(merchantId, paymentId, refundId)
        .map(RefundView::of)
        .orElseThrow(RefundService::refundNotFound);
  }

  /** The latest refunds of a payment, newest first. */
  @Transactional(readOnly = true)
  public List<RefundView> list(UUID merchantId, UUID paymentId) {
    payments.find(merchantId, paymentId).orElseThrow(PaymentQueryService::paymentNotFound);
    return refunds.list(merchantId, paymentId, LIST_LIMIT).stream().map(RefundView::of).toList();
  }

  public static PaymentException refundNotFound() {
    return new PaymentException(PaymentException.Reason.REFUND_NOT_FOUND, "No such refund exists.");
  }

  @Transactional
  public void providerOutcomeUnknown(UUID eventId, UUID paymentId, UUID refundId) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    lock(paymentId);
    Stored stored = refund(paymentId, refundId);
    if (stored.refund().status() != RefundStatus.PENDING_PROCESSOR) {
      ignore("unknown outcome", stored.refund());
      return;
    }
    stored.refund().providerOutcomeUnknown(now());
    refunds.update(stored.refund(), stored.progress()); // Keep expecting the adapter's answer.
  }

  @Transactional
  public void operationCompleted(UUID eventId, OperationResult result) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    Payment payment = lock(result.paymentId());
    Stored stored = refund(result.paymentId(), result.operationId());
    Refund refund = stored.refund();
    if (refund.status() == statusAfter(result.outcome())) {
      ignore("repeated outcome " + result.outcome(), refund);
      return;
    }
    Instant now = now();
    long amount = refund.details().money().amountMinor();
    int requests = stored.progress().requestsSent();
    switch (result.outcome()) {
      case REFUNDED -> {
        refund.succeed(result.providerReference(), now);
        payment.refundSucceeded(amount, now);
        refunds.update(refund, waiting(1, now));
        events.requestRefundPosting(refund, eventId);
      }
      case DECLINED, FAILED -> {
        refund.decline(result.providerReference(), result.providerResponseCode(), now);
        payment.refundFailed(amount, now);
        refunds.update(refund, new Progress(requests, null));
      }
      case UNRESOLVED -> { // The money may be gone, so it stays set aside.
        refund.requireManualReview(now);
        refunds.update(refund, new Progress(requests, null));
      }
    }
    payments.update(payment);
    events.refundStatusChanged(refund, stored.version() + 1, payment, eventId);
  }

  @Transactional
  public void ledgerPosted(UUID eventId, UUID paymentId, UUID refundId) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    lock(paymentId);
    Stored stored = refund(paymentId, refundId);
    if (stored.refund().status() != RefundStatus.SUCCEEDED) {
      throw new IllegalStateException(
          "The ledger posted refund " + refundId + ", which has not succeeded");
    }
    refunds.update(stored.refund(), new Progress(stored.progress().requestsSent(), null));
  }

  @Transactional(readOnly = true)
  public List<UUID> overdue(int limit) {
    return refunds.overdue(now(), limit);
  }

  /** Asks again for an overdue answer. Safe to repeat: receivers recognise the refund. */
  @Transactional
  public void askAgain(UUID refundId) {
    UUID paymentId = stored(refundId).refund().details().paymentId();
    Payment payment = lock(paymentId);
    Stored stored = stored(refundId); // Read again, now that nobody else can change it.
    Refund refund = stored.refund();
    Instant now = now();
    Instant due = stored.progress().nextRequestAt();
    if (due == null || due.isAfter(now)) {
      return; // Answered, or asked by another instance, in the meantime.
    }
    if (refund.status() == RefundStatus.SUCCEEDED) {
      events.requestRefundPosting(refund, null);
    } else {
      events.requestRefund(refund, payment);
    }
    int requests = stored.progress().requestsSent() + 1;
    refunds.update(refund, waiting(requests, now));
    LOG.warn("Refund {} got no answer while {}. Request {}.", refundId, refund.status(), requests);
  }

  private Progress waiting(int requestsSent, Instant now) {
    return new Progress(requestsSent, now.plus(properties.waitAfter(requestsSent)));
  }

  private static RefundStatus statusAfter(Outcome outcome) {
    return switch (outcome) {
      case REFUNDED -> RefundStatus.SUCCEEDED;
      case DECLINED, FAILED -> RefundStatus.DECLINED;
      case UNRESOLVED -> RefundStatus.FAILED_REQUIRES_REVIEW;
    };
  }

  private static void ignore(String answer, Refund refund) {
    LOG.info("Ignoring {} for refund {} in {}", answer, refund.id(), refund.status());
  }

  private Payment lock(UUID paymentId) {
    return payments
        .findForUpdate(paymentId)
        .orElseThrow(() -> new IllegalStateException("Unknown payment " + paymentId));
  }

  private Stored refund(UUID paymentId, UUID refundId) {
    Stored stored = stored(refundId);
    if (!stored.refund().details().paymentId().equals(paymentId)) {
      throw new IllegalStateException(
          "Refund " + refundId + " does not belong to payment " + paymentId);
    }
    return stored;
  }

  private Stored stored(UUID refundId) {
    return refunds
        .find(refundId)
        .orElseThrow(() -> new IllegalStateException("Unknown refund " + refundId));
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }
}
