package com.example.risk.domain.policy;

import com.example.risk.domain.model.Assessment;
import com.example.risk.domain.model.Decision;
import com.example.risk.domain.model.PaymentToAssess;
import java.util.List;
import java.util.TreeSet;

/** A published version of all rules. The most severe rule decides. */
public record RuleSet(String version, List<RiskRule> rules) {

  public RuleSet {
    if (rules.isEmpty()) {
      throw new IllegalArgumentException("Rule set " + version + " would approve everything");
    }
    rules = List.copyOf(rules);
  }

  /** Gives every reason, not only the deciding one, because an analyst needs them all. */
  public Assessment assess(PaymentToAssess payment, RiskSignals signals) {
    Decision worst = Decision.APPROVE;
    var reasons = new TreeSet<String>();
    for (RiskRule rule : rules) {
      Decision decision = rule.check(payment, signals);
      if (decision != Decision.APPROVE) {
        reasons.add(rule.reasonCode());
      }
      worst = decision.compareTo(worst) > 0 ? decision : worst;
    }
    return new Assessment(worst, List.copyOf(reasons), version);
  }
}
