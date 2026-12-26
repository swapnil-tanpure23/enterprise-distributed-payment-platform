package com.example.payment.domain;

import static com.example.payment.domain.model.PaymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.model.CaptureMode;
import com.example.payment.domain.model.Money;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.PaymentStatus;
import com.example.payment.domain.model.StateTransition;
import com.example.payment.domain.policy.PaymentTransitionPolicy;
import com.example.platform.kernel.CurrencyCode;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentStateMachineTest {

  private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

  /** The complete matrix, written out separately so an accidental policy change fails here. */
  static Stream<Arguments> matrix() {
    return Stream.of(
        Arguments.of(CREATED, EnumSet.of(VALIDATING, CANCELLED)),
        Arguments.of(VALIDATING, EnumSet.of(PENDING_RISK, CANCELLED)),
        Arguments.of(
            PENDING_RISK, EnumSet.of(PENDING_REVIEW, PENDING_PROCESSOR, DECLINED, CANCELLED)),
        Arguments.of(PENDING_REVIEW, EnumSet.of(PENDING_PROCESSOR, DECLINED, CANCELLED)),
        Arguments.of(
            PENDING_PROCESSOR, EnumSet.of(AUTHORIZED, CAPTURED, DECLINED, PROCESSING_UNKNOWN)),
        Arguments.of(
            PROCESSING_UNKNOWN, EnumSet.of(AUTHORIZED, CAPTURED, DECLINED, FAILED_REQUIRES_REVIEW)),
        Arguments.of(FAILED_REQUIRES_REVIEW, EnumSet.of(AUTHORIZED, CAPTURED, DECLINED)),
        Arguments.of(AUTHORIZED, EnumSet.of(CAPTURED)),
        Arguments.of(CAPTURED, EnumSet.of(PARTIALLY_REFUNDED, REFUNDED)),
        Arguments.of(PARTIALLY_REFUNDED, EnumSet.of(REFUNDED)),
        Arguments.of(DECLINED, EnumSet.noneOf(PaymentStatus.class)),
        Arguments.of(CANCELLED, EnumSet.noneOf(PaymentStatus.class)),
        Arguments.of(REFUNDED, EnumSet.noneOf(PaymentStatus.class)));
  }

  @ParameterizedTest
  @MethodSource("matrix")
  void allowsExactlyTheDocumentedTransitions(PaymentStatus from, Set<PaymentStatus> allowed) {
    for (PaymentStatus to : PaymentStatus.values()) {
      assertThat(PaymentTransitionPolicy.allows(from, to))
          .as("%s -> %s", from, to)
          .isEqualTo(allowed.contains(to));
    }
  }

  @Test
  void matrixCoversEveryState() {
    assertThat(matrix().map(a -> a.get()[0])).containsExactlyInAnyOrder((Object[]) values());
  }

  @Test
  void acceptedPaymentAwaitsRiskWithFullHistory() {
    Payment payment = Payment.accept(details());

    assertThat(payment.status()).isEqualTo(PENDING_RISK);
    assertThat(payment.newTransitions())
        .extracting(StateTransition::to)
        .containsExactly(CREATED, VALIDATING, PENDING_RISK);
  }

  @ParameterizedTest
  @EnumSource(names = {"CREATED", "VALIDATING", "PENDING_RISK", "PENDING_REVIEW"})
  void canBeCancelledBeforeTheProviderBoundary(PaymentStatus status) {
    Payment payment = Payment.restore(details(), status, null, null, 3, 3, NOW);

    payment.cancel(NOW.plusSeconds(1));

    assertThat(payment.status()).isEqualTo(CANCELLED);
    assertThat(payment.newTransitions())
        .containsExactly(
            new StateTransition(4, status, CANCELLED, "MERCHANT_REQUEST", NOW.plusSeconds(1)));
  }

  @ParameterizedTest
  @EnumSource(
      mode = EnumSource.Mode.EXCLUDE,
      names = {"CREATED", "VALIDATING", "PENDING_RISK", "PENDING_REVIEW"})
  void cannotBeCancelledAfterwards(PaymentStatus status) {
    Payment payment = Payment.restore(details(), status, null, null, 3, 3, NOW);

    assertThatThrownBy(() -> payment.cancel(NOW))
        .isInstanceOfSatisfying(
            PaymentException.class,
            e ->
                assertThat(e.reason()).isEqualTo(PaymentException.Reason.INVALID_STATE_TRANSITION));
    assertThat(payment.status()).isEqualTo(status);
    assertThat(payment.newTransitions()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1, Long.MIN_VALUE})
  void moneyMustBePositive(long amount) {
    assertThatThrownBy(() -> new Money(amount, CurrencyCode.INR))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Payment.Details details() {
    return new Payment.Details(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "ORDER-1",
        new Money(12_550, CurrencyCode.INR),
        "tok_test_visa_approved",
        CaptureMode.AUTOMATIC,
        null,
        NOW);
  }
}
