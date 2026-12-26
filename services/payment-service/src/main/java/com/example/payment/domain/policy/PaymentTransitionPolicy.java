package com.example.payment.domain.policy;

import static com.example.payment.domain.model.PaymentStatus.AUTHORIZED;
import static com.example.payment.domain.model.PaymentStatus.CANCELLED;
import static com.example.payment.domain.model.PaymentStatus.CAPTURED;
import static com.example.payment.domain.model.PaymentStatus.CREATED;
import static com.example.payment.domain.model.PaymentStatus.DECLINED;
import static com.example.payment.domain.model.PaymentStatus.FAILED_REQUIRES_REVIEW;
import static com.example.payment.domain.model.PaymentStatus.PARTIALLY_REFUNDED;
import static com.example.payment.domain.model.PaymentStatus.PENDING_PROCESSOR;
import static com.example.payment.domain.model.PaymentStatus.PENDING_REVIEW;
import static com.example.payment.domain.model.PaymentStatus.PENDING_RISK;
import static com.example.payment.domain.model.PaymentStatus.PROCESSING_UNKNOWN;
import static com.example.payment.domain.model.PaymentStatus.REFUNDED;
import static com.example.payment.domain.model.PaymentStatus.VALIDATING;

import com.example.payment.domain.model.PaymentStatus;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * The only place that says which payment state changes are legal.
 *
 * <p>Cancellation stops at PENDING_PROCESSOR: from there the provider may already have been asked
 * to move money. For the same reason nothing leads back to PENDING_PROCESSOR from an unknown
 * outcome, which would submit the payment twice.
 */
public final class PaymentTransitionPolicy {

  private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED =
      new EnumMap<>(
          Map.ofEntries(
              Map.entry(CREATED, Set.of(VALIDATING, CANCELLED)),
              Map.entry(VALIDATING, Set.of(PENDING_RISK, CANCELLED)),
              Map.entry(
                  PENDING_RISK, Set.of(PENDING_REVIEW, PENDING_PROCESSOR, DECLINED, CANCELLED)),
              Map.entry(PENDING_REVIEW, Set.of(PENDING_PROCESSOR, DECLINED, CANCELLED)),
              Map.entry(
                  PENDING_PROCESSOR, Set.of(AUTHORIZED, CAPTURED, DECLINED, PROCESSING_UNKNOWN)),
              Map.entry(
                  PROCESSING_UNKNOWN,
                  Set.of(AUTHORIZED, CAPTURED, DECLINED, FAILED_REQUIRES_REVIEW)),
              Map.entry(FAILED_REQUIRES_REVIEW, Set.of(AUTHORIZED, CAPTURED, DECLINED)),
              Map.entry(AUTHORIZED, Set.of(CAPTURED)),
              Map.entry(CAPTURED, Set.of(PARTIALLY_REFUNDED, REFUNDED)),
              Map.entry(PARTIALLY_REFUNDED, Set.of(REFUNDED)),
              Map.entry(DECLINED, Set.of()),
              Map.entry(CANCELLED, Set.of()),
              Map.entry(REFUNDED, Set.of())));

  private PaymentTransitionPolicy() {}

  public static boolean allows(PaymentStatus from, PaymentStatus to) {
    return ALLOWED.get(from).contains(to);
  }
}
