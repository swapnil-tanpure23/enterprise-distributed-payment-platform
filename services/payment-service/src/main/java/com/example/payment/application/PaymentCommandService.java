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
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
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

  /** {@code replayed} means this repeats the response of an earlier identical request. */
  public record Result(PaymentView payment, int responseStatus, boolean replayed) {}

  private static final int ACCEPTED = 202;
  private static final int OK = 200;

  private final PaymentRepository payments;
  private final IdempotencyStore idempotency;
  private final DailyUsage dailyUsage;
  private final PaymentEvents events;
  private final Clock clock;

  public PaymentCommandService(
      PaymentRepository payments,
      IdempotencyStore idempotency,
      DailyUsage dailyUsage,
      PaymentEvents events,
      Clock clock) {
    this.payments = payments;
    this.idempotency = idempotency;
    this.dailyUsage = dailyUsage;
    this.events = events;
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
  public Result create(MerchantProfile merchant, CreatePayment command) {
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
            ACCEPTED,
            PaymentView.of(payment));
    if (!idempotency.tryInsert(entry, now)) {
      return replay(entry);
    }

    checkMerchantMayPay(merchant, command.money());
    payments.insert(payment);
    events.created(payment);
    // Last, because it locks a row shared by all of the merchant's payments today.
    if (!dailyUsage.tryReserve(
        merchant.id(), utcDay(now), command.money(), merchant.dailyLimitMinor())) {
      throw new PaymentException(
          Reason.DAILY_LIMIT_EXCEEDED, "This payment would exceed the merchant's daily limit.");
    }
    return new Result(entry.response(), ACCEPTED, false);
  }

  /** Cancels a payment that has not yet reached the provider. */
  @Transactional
  public Result cancel(UUID merchantId, UUID paymentId, String idempotencyKey) {
    Instant now = now();
    Payment payment =
        payments
            .findForUpdate(merchantId, paymentId)
            .orElseThrow(PaymentQueryService::paymentNotFound);
    String fingerprint = RequestFingerprint.of("cancel-payment", paymentId);
    // The row lock makes a concurrent retry wait here until the first attempt has committed.
    var earlier = idempotency.find(merchantId, idempotencyKey);
    if (earlier.isPresent()) {
      return replay(earlier.get(), fingerprint);
    }

    payment.cancel(now);
    payments.update(payment);
    dailyUsage.release(
        merchantId, utcDay(payment.details().createdAt()), payment.details().money());
    Entry entry = new Entry(merchantId, idempotencyKey, fingerprint, OK, PaymentView.of(payment));
    if (!idempotency.tryInsert(entry, now)) {
      // Claimed meanwhile by an operation on another payment.
      throw keyReused();
    }
    return new Result(entry.response(), OK, false);
  }

  private Result replay(Entry attempted) {
    Entry stored =
        idempotency
            .find(attempted.merchantId(), attempted.key())
            .orElseThrow(() -> new IllegalStateException("Idempotency record disappeared"));
    return replay(stored, attempted.fingerprint());
  }

  private static Result replay(Entry stored, String fingerprint) {
    if (!stored.fingerprint().equals(fingerprint)) {
      throw keyReused();
    }
    return new Result(stored.response(), stored.responseStatus(), true);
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

  private static PaymentException keyReused() {
    return new PaymentException(
        Reason.IDEMPOTENCY_KEY_REUSED,
        "This idempotency key was already used for a different request.");
  }

  private static LocalDate utcDay(Instant instant) {
    return LocalDate.ofInstant(instant, ZoneOffset.UTC);
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }
}
