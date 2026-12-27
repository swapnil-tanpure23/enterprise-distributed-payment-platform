package com.example.payment.domain;

import static com.example.payment.domain.model.RefundStatus.DECLINED;
import static com.example.payment.domain.model.RefundStatus.FAILED_REQUIRES_REVIEW;
import static com.example.payment.domain.model.RefundStatus.PENDING_PROCESSOR;
import static com.example.payment.domain.model.RefundStatus.PROCESSING_UNKNOWN;
import static com.example.payment.domain.model.RefundStatus.SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.exception.PaymentException.Reason;
import com.example.payment.domain.model.CaptureMode;
import com.example.payment.domain.model.Money;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.PaymentStatus;
import com.example.payment.domain.model.RefundStatus;
import com.example.platform.kernel.CurrencyCode;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RefundRulesTest {

  private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

  @Test
  void refundsUnderWayCountTowardsTheLimit() {
    Payment payment = payment(PaymentStatus.CAPTURED);
    payment.reserveRefund(60, NOW);

    assertThat(refusal(payment, 41)).isEqualTo(Reason.AMOUNT_EXCEEDS_REFUNDABLE);
    payment.reserveRefund(40, NOW);
    assertThat(refusal(payment, 1)).isEqualTo(Reason.AMOUNT_EXCEEDS_REFUNDABLE);
  }

  @Test
  void onlyADeclinedRefundFreesItsAmount() {
    Payment payment = payment(PaymentStatus.CAPTURED);
    payment.reserveRefund(60, NOW);
    payment.reserveRefund(40, NOW);

    payment.refundSucceeded(60, NOW);
    assertThat(refusal(payment, 1)).isEqualTo(Reason.AMOUNT_EXCEEDS_REFUNDABLE);
    payment.refundFailed(40, NOW);

    assertThat(payment.refunded()).isEqualTo(60);
    assertThat(payment.refundPending()).isZero();
    payment.reserveRefund(40, NOW);
  }

  @Test
  void hugeAmountCannotWrapAround() {
    Payment payment = payment(PaymentStatus.CAPTURED);
    payment.reserveRefund(60, NOW);

    assertThat(refusal(payment, Long.MAX_VALUE)).isEqualTo(Reason.AMOUNT_EXCEEDS_REFUNDABLE);
  }

  @ParameterizedTest
  @EnumSource(
      mode = EnumSource.Mode.EXCLUDE,
      names = {"CAPTURED"})
  void onlyCapturedMoneyCanBeRefunded(PaymentStatus status) {
    assertThat(refusal(payment(status), 1)).isEqualTo(Reason.INVALID_STATE_TRANSITION);
  }

  @Test
  void refundStatesFollowTheDocumentedOrder() {
    var allowed =
        Map.of(
            PENDING_PROCESSOR,
            Set.of(PROCESSING_UNKNOWN, SUCCEEDED, DECLINED, FAILED_REQUIRES_REVIEW),
            PROCESSING_UNKNOWN,
            Set.of(SUCCEEDED, DECLINED, FAILED_REQUIRES_REVIEW),
            FAILED_REQUIRES_REVIEW,
            Set.of(SUCCEEDED, DECLINED),
            SUCCEEDED,
            EnumSet.noneOf(RefundStatus.class),
            DECLINED,
            EnumSet.noneOf(RefundStatus.class));
    for (RefundStatus from : RefundStatus.values()) {
      for (RefundStatus to : RefundStatus.values()) {
        assertThat(from.canBecome(to))
            .as("%s -> %s", from, to)
            .isEqualTo(allowed.get(from).contains(to));
      }
    }
  }

  private static Reason refusal(Payment payment, long amount) {
    return catchThrowableOfType(PaymentException.class, () -> payment.reserveRefund(amount, NOW))
        .reason();
  }

  private static Payment payment(PaymentStatus status) {
    return Payment.restore(
        new Payment.Details(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "ORDER-1",
            new Money(100, CurrencyCode.INR),
            "tok_test_visa_approved",
            CaptureMode.AUTOMATIC,
            null,
            NOW),
        status,
        null,
        null,
        3,
        3,
        0,
        0,
        NOW);
  }
}
