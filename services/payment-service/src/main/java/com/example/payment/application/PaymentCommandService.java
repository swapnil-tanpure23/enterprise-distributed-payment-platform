package com.example.payment.application;

import com.example.payment.application.IdempotencyStore.Entry;
import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.exception.PaymentException.Reason;
import com.example.payment.domain.model.CaptureMode;
import com.example.payment.domain.model.Money;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.port.DailyUsage;
import com.example.payment.domain.port.PaymentRepository;
import com.example.platform.kernel.UuidV7;
import com.example.platform.merchant.MerchantProfile;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Changes payments. Each public method is one transaction. */
@Service
public class PaymentCommandService {

  public record CreatePayment(
      String idempotencyKey,
      String merchantReference,
      Money money,
      String paymentMethodToken,
      CaptureMode captureMode,
      String description) {

    @Override
    public String toString() {
      return "CreatePayment[" + merchantReference + "]";
    }
  }

  private static final int ACCEPTED = 202;
  private static final int OK = 200;

  private final PaymentRepository payments;
  private final IdempotencyStore idempotency;
  private final DailyUsage dailyUsage;
  private final PaymentEvents events;
  private final PaymentSagaService saga;
  private final Clock clock;

  public PaymentCommandService(
      PaymentRepository payments,
      IdempotencyStore idempotency,
      DailyUsage dailyUsage,
      PaymentEvents events,
      PaymentSagaService saga,
      Clock clock) {
    this.payments = payments;
    this.idempotency = idempotency;
    this.dailyUsage = dailyUsage;
    this.events = events;
    this.saga = saga;
    this.clock = clock;
  }

  /**
   * Accepts a payment at most once per idempotency key.
   *
   * <p>The key is claimed before business rules run, so retrying an accepted request returns the
   * original answer even if the merchant's limits or status have changed since. A rejected request
   * rolls the claim back, leaving the key free for a corrected attempt.
   */
  @Transactional
  public CommandResult<PaymentView> create(MerchantProfile merchant, CreatePayment command) {
    Instant now = now();
    Payment payment =
        Payment.accept(
            new Payment.Details(
                UuidV7.generate(now),
                merchant.id(),
                command.merchantReference(),
                command.money(),
                command.paymentMethodToken(),
                command.captureMode(),
                command.description(),
                now));
    PaymentView view = PaymentView.of(payment);
    Entry entry =
        new Entry(
            merchant.id(),
            command.idempotencyKey(),
            RequestFingerprint.of(
                "create-payment",
                command.merchantReference(),
                command.money().amountMinor(),
                command.money().currency(),
                command.paymentMethodToken(),
                command.captureMode(),
                command.description()),
            payment.id(),
            ACCEPTED,
            view);
    if (!idempotency.tryInsert(entry, now)) {
      return idempotency
          .replay(entry.merchantId(), entry.key(), entry.fingerprint(), PaymentView.class)
          .orElseThrow(() -> new IllegalStateException("Idempotency record disappeared"));
    }

    checkMerchantMayPay(merchant, command.money());
    payments.insert(payment);
    events.created(payment);
    saga.start(payment);
    // Last, because it locks a row shared by all of the merchant's payments today.
    if (!dailyUsage.tryReserve(
        merchant.id(), DailyUsage.dayOf(now), command.money(), merchant.dailyLimitMinor())) {
      throw new PaymentException(
          Reason.DAILY_LIMIT_EXCEEDED, "This payment would exceed the merchant's daily limit.");
    }
    return new CommandResult<>(view, ACCEPTED, false);
  }

  /** Cancels a payment that has not yet reached the provider. */
  @Transactional
  public CommandResult<PaymentView> cancel(UUID merchantId, UUID paymentId, String idempotencyKey) {
    Instant now = now();
    Payment payment =
        payments
            .findForUpdate(merchantId, paymentId)
            .orElseThrow(PaymentQueryService::paymentNotFound);
    String fingerprint = RequestFingerprint.of("cancel-payment", paymentId);
    // The row lock makes a concurrent retry wait here until the first attempt has committed.
    var earlier = idempotency.replay(merchantId, idempotencyKey, fingerprint, PaymentView.class);
    if (earlier.isPresent()) {
      return earlier.get();
    }

    payment.cancel(now);
    payments.update(payment);
    saga.cancelled(payment);
    dailyUsage.release(
        merchantId, DailyUsage.dayOf(payment.details().createdAt()), payment.details().money());
    events.statusChanged(payment, null);
    PaymentView view = PaymentView.of(payment);
    Entry entry = new Entry(merchantId, idempotencyKey, fingerprint, paymentId, OK, view);
    if (!idempotency.tryInsert(entry, now)) {
      // Claimed meanwhile by an operation on another payment.
      throw keyReused();
    }
    return new CommandResult<>(view, OK, false);
  }

  private static void checkMerchantMayPay(MerchantProfile merchant, Money money) {
    if (!merchant.active()) {
      throw new PaymentException(
          Reason.MERCHANT_SUSPENDED, "This merchant cannot accept new payments.");
    }
    if (money.currency() != merchant.currency()) {
      throw new PaymentException(
          Reason.CURRENCY_NOT_SUPPORTED,
          "This merchant accepts payments in " + merchant.currency() + " only.");
    }
    if (money.amountMinor() > merchant.perTransactionLimitMinor()) {
      throw new PaymentException(
          Reason.TRANSACTION_LIMIT_EXCEEDED,
          "The amount exceeds the merchant's per-transaction limit.");
    }
  }

  static PaymentException keyReused() {
    return new PaymentException(
        Reason.IDEMPOTENCY_KEY_REUSED,
        "This idempotency key was already used for a different request.");
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }
}
