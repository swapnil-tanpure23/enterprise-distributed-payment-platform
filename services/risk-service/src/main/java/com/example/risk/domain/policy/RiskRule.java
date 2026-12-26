package com.example.risk.domain.policy;

import com.example.risk.domain.model.Decision;
import com.example.risk.domain.model.PaymentToAssess;
import com.example.risk.domain.model.RiskLevel;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/** One configured rule. The same payment and signals always give the same decision. */
public sealed interface RiskRule {

  Decision check(PaymentToAssess payment, RiskSignals signals);

  /** Recorded when the rule does not approve. */
  String reasonCode();

  record Thresholds(long reviewFrom, long declineFrom) {

    Decision of(long value) {
      if (value >= declineFrom) {
        return Decision.DECLINE;
      }
      return value >= reviewFrom ? Decision.REVIEW : Decision.APPROVE;
    }
  }

  /** A currency without thresholds goes to review, rather than through unchecked. */
  record Amount(Map<String, Thresholds> byCurrency) implements RiskRule {

    @Override
    public Decision check(PaymentToAssess payment, RiskSignals signals) {
      Thresholds thresholds = byCurrency.get(payment.currency());
      return thresholds == null ? Decision.REVIEW : thresholds.of(payment.amountMinor());
    }

    @Override
    public String reasonCode() {
      return "HIGH_AMOUNT";
    }
  }

  record BlockedInstrument(Set<String> tokens) implements RiskRule {

    @Override
    public Decision check(PaymentToAssess payment, RiskSignals signals) {
      return tokens.contains(payment.paymentMethodToken()) ? Decision.DECLINE : Decision.APPROVE;
    }

    @Override
    public String reasonCode() {
      return "BLOCKED_INSTRUMENT";
    }
  }

  record MerchantLevel() implements RiskRule {

    @Override
    public Decision check(PaymentToAssess payment, RiskSignals signals) {
      RiskLevel level = signals.merchantLevel();
      return switch (level) {
        case NORMAL -> Decision.APPROVE;
        case HIGH -> Decision.REVIEW;
        case BLOCKED -> Decision.DECLINE;
      };
    }

    @Override
    public String reasonCode() {
      return "MERCHANT_RISK_LEVEL";
    }
  }

  record Velocity(Duration window, Thresholds thresholds) implements RiskRule {

    @Override
    public Decision check(PaymentToAssess payment, RiskSignals signals) {
      return thresholds.of(signals.merchantPayments(window));
    }

    @Override
    public String reasonCode() {
      return "HIGH_VELOCITY";
    }
  }

  record RepeatedAttempts(Duration window, long reviewFrom) implements RiskRule {

    @Override
    public Decision check(PaymentToAssess payment, RiskSignals signals) {
      return signals.sameAttempts(window) >= reviewFrom ? Decision.REVIEW : Decision.APPROVE;
    }

    @Override
    public String reasonCode() {
      return "REPEATED_ATTEMPTS";
    }
  }
}
