package com.example.risk.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.risk.domain.model.Decision;
import com.example.risk.domain.model.PaymentToAssess;
import com.example.risk.domain.model.RiskLevel;
import com.example.risk.domain.policy.RiskRule;
import com.example.risk.domain.policy.RiskRule.Thresholds;
import com.example.risk.domain.policy.RiskSignals;
import com.example.risk.domain.policy.RuleSet;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RuleSetTest {

  private static final Duration WINDOW = Duration.ofMinutes(5);
  private static final RuleSet RULES =
      new RuleSet(
          "test",
          List.of(
              new RiskRule.Amount(Map.of("INR", new Thresholds(1_000, 10_000))),
              new RiskRule.BlockedInstrument(Set.of("tok_test_blocked")),
              new RiskRule.MerchantLevel(),
              new RiskRule.Velocity(WINDOW, new Thresholds(10, 20)),
              new RiskRule.RepeatedAttempts(WINDOW, 3)));

  @ParameterizedTest
  @CsvSource({
    // amount, currency, token, payments, same attempts, level, decision, reasons
    "999,   INR, tok_test_ok,      9,  2, NORMAL,  APPROVE, ''",
    "1000,  INR, tok_test_ok,      1,  1, NORMAL,  REVIEW,  HIGH_AMOUNT",
    "9999,  INR, tok_test_ok,      1,  1, NORMAL,  REVIEW,  HIGH_AMOUNT",
    "10000, INR, tok_test_ok,      1,  1, NORMAL,  DECLINE, HIGH_AMOUNT",
    "1,     USD, tok_test_ok,      1,  1, NORMAL,  REVIEW,  HIGH_AMOUNT",
    "1,     INR, tok_test_blocked, 1,  1, NORMAL,  DECLINE, BLOCKED_INSTRUMENT",
    "1,     INR, tok_test_ok,      10, 1, NORMAL,  REVIEW,  HIGH_VELOCITY",
    "1,     INR, tok_test_ok,      20, 1, NORMAL,  DECLINE, HIGH_VELOCITY",
    "1,     INR, tok_test_ok,      1,  3, NORMAL,  REVIEW,  REPEATED_ATTEMPTS",
    "1,     INR, tok_test_ok,      1,  1, HIGH,    REVIEW,  MERCHANT_RISK_LEVEL",
    "1,     INR, tok_test_ok,      1,  1, BLOCKED, DECLINE, MERCHANT_RISK_LEVEL",
    "1000,  INR, tok_test_ok,      20, 1, HIGH,    DECLINE,"
        + " HIGH_AMOUNT HIGH_VELOCITY MERCHANT_RISK_LEVEL",
  })
  void mostSevereRuleDecidesAndEveryReasonIsGiven(
      long amount,
      String currency,
      String token,
      long payments,
      long sameAttempts,
      RiskLevel level,
      Decision decision,
      String reasons) {
    var payment =
        new PaymentToAssess(
            UUID.randomUUID(), UUID.randomUUID(), amount, currency, token, Instant.EPOCH);

    var assessment = RULES.assess(payment, signals(payments, sameAttempts, level));

    assertThat(assessment.decision()).isEqualTo(decision);
    assertThat(String.join(" ", assessment.reasonCodes())).isEqualTo(reasons);
    assertThat(assessment.ruleSetVersion()).isEqualTo("test");
  }

  @Test
  void ruleSetWithoutRulesIsRefused() {
    assertThatThrownBy(() -> new RuleSet("empty", List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static RiskSignals signals(long payments, long sameAttempts, RiskLevel level) {
    return new RiskSignals() {
      @Override
      public long merchantPayments(Duration window) {
        return payments;
      }

      @Override
      public long sameAttempts(Duration window) {
        return sameAttempts;
      }

      @Override
      public RiskLevel merchantLevel() {
        return level;
      }
    };
  }
}
