package com.example.reconciliation.domain.policy;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.kernel.CurrencyCode;
import com.example.reconciliation.domain.model.MatchStatus;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.Operation.Outcome;
import com.example.reconciliation.domain.model.Operation.Type;
import com.example.reconciliation.domain.model.SettlementRow;
import com.example.reconciliation.domain.model.SettlementRow.Status;
import com.example.reconciliation.domain.policy.MatchingPolicy.Earlier;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MatchingPolicyTest {

  private static final UUID ID = UUID.fromString("c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80");
  private static final Instant REQUESTED = Instant.parse("2026-12-27T10:00:00Z");
  private static final Instant COMPLETED = Instant.parse("2026-12-27T10:01:00Z");

  @ParameterizedTest
  @CsvSource({
    // type, what we believe, what the provider reports, result
    "CHARGE, CAPTURED,   CAPTURED, MATCHED",
    "CHARGE, DECLINED,   CAPTURED, STATUS_MISMATCH",
    "CHARGE, FAILED,     CAPTURED, STATUS_MISMATCH",
    "CHARGE, UNRESOLVED, CAPTURED, UNRESOLVED",
    "CHARGE, CAPTURED,   REFUNDED, STATUS_MISMATCH",
    "CHARGE, UNRESOLVED, REFUNDED, STATUS_MISMATCH",
    "REFUND, REFUNDED,   REFUNDED, MATCHED",
    "REFUND, DECLINED,   REFUNDED, STATUS_MISMATCH",
    "REFUND, FAILED,     REFUNDED, STATUS_MISMATCH",
    "REFUND, UNRESOLVED, REFUNDED, UNRESOLVED",
    "REFUND, REFUNDED,   CAPTURED, STATUS_MISMATCH",
  })
  void comparesOutcomes(Type type, Outcome ours, Status theirs, MatchStatus expected) {
    String reference = ours == Outcome.UNRESOLVED ? null : "sim_1";
    assertThat(classify(row("sim_1", ID.toString(), theirs, 100, "INR", 30), type, ours, reference))
        .isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        // provider's reference, our reference, amount, currency, seconds after the request, result
        "sim_1, c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80, 100, INR, 30,  MATCHED",
        "sim_1, C1B0A5A2-5C0E-4A58-9A5E-3F4C5D6E7F80, 100, INR, 30,  MATCHED",
        "sim_1, -,                                    100, INR, 30,  MATCHED",
        "sim_2, c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80, 100, INR, 30,  REFERENCE_MISMATCH",
        "sim_1, something-else,                       100, INR, 30,  REFERENCE_MISMATCH",
        "sim_1, -,                                    101, INR, 30,  AMOUNT_MISMATCH",
        "sim_1, -,                                    100, USD, 30,  AMOUNT_MISMATCH",
        "sim_1, -,                                    100, INR, -5,  MATCHED",
        "sim_1, -,                                    100, INR, -6,  DATE_MISMATCH",
        "sim_1, -,                                    100, INR, 65,  MATCHED",
        "sim_1, -,                                    100, INR, 66,  DATE_MISMATCH",
      })
  void comparesReferencesAmountAndTime(
      String theirs, String ours, long amount, String currency, long seconds, MatchStatus result) {
    assertThat(
            classify(
                row(theirs, ours, Status.CAPTURED, amount, currency, seconds),
                Type.CHARGE,
                Outcome.CAPTURED,
                "sim_1"))
        .isEqualTo(result);
  }

  /** Otherwise an analyst would be offered to confirm the wrong amount. */
  @Test
  void unresolvedOperationWithAnotherAmountIsAMismatch() {
    var row = row("sim_1", ID.toString(), Status.CAPTURED, 101, "INR", 30);
    assertThat(classify(row, Type.CHARGE, Outcome.UNRESOLVED, null))
        .isEqualTo(MatchStatus.AMOUNT_MISMATCH);
  }

  @Test
  void earlierRowsAndUnknownOperationsComeFirst() {
    var row = row("sim_1", null, Status.CAPTURED, 100, "INR", 30);
    assertThat(MatchingPolicy.classify(row, null, Earlier.NONE, Duration.ZERO))
        .isEqualTo(MatchStatus.MISSING_INTERNAL);
    assertThat(MatchingPolicy.classify(row, null, Earlier.IDENTICAL, Duration.ZERO))
        .isEqualTo(MatchStatus.REPEATED);
    assertThat(MatchingPolicy.classify(row, null, Earlier.SIMILAR, Duration.ZERO))
        .isEqualTo(MatchStatus.DUPLICATE_PROVIDER_ROW);
  }

  private static SettlementRow row(
      String theirs, String ours, Status status, long amount, String currency, long seconds) {
    return new SettlementRow(
        "stl_1",
        theirs,
        ours,
        status,
        amount,
        CurrencyCode.valueOf(currency),
        REQUESTED.plusSeconds(seconds));
  }

  private static MatchStatus classify(
      SettlementRow row, Type type, Outcome outcome, String providerReference) {
    var operation =
        new Operation(
            ID,
            UUID.randomUUID(),
            type,
            outcome,
            providerReference,
            100,
            "INR",
            REQUESTED,
            COMPLETED);
    return MatchingPolicy.classify(row, operation, Earlier.NONE, Duration.ofSeconds(5));
  }
}
