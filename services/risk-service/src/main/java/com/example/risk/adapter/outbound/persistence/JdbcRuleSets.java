package com.example.risk.adapter.outbound.persistence;

import com.example.risk.domain.policy.RiskRule;
import com.example.risk.domain.policy.RiskRule.Thresholds;
import com.example.risk.domain.policy.RuleSet;
import com.example.risk.domain.port.RuleSets;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** A rule it cannot read stops evaluation, because skipping one would let payments through. */
@Repository
class JdbcRuleSets implements RuleSets {

  record Blocked(Set<String> tokens) {}

  record Window(long windowMinutes, long reviewFrom, Long declineFrom) {

    Duration duration() {
      return Duration.ofMinutes(windowMinutes);
    }
  }

  private record Row(String version, String key, String config) {}

  private final JdbcClient jdbc;
  private final ObjectMapper json;

  JdbcRuleSets(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Override
  public RuleSet active() {
    var rows =
        jdbc.sql(
                """
                SELECT s.version, r.rule_key, r.rule_config
                FROM risk_rule_sets s JOIN risk_rules r ON r.rule_set_version = s.version
                WHERE s.active AND r.enabled ORDER BY r.rule_key
                """)
            .query((rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3)))
            .list();
    if (rows.isEmpty()) {
      throw new IllegalStateException("No risk rule set is active");
    }
    return new RuleSet(rows.getFirst().version(), rows.stream().map(this::rule).toList());
  }

  private RiskRule rule(Row row) {
    try {
      return switch (row.key()) {
        case "amount" ->
            new RiskRule.Amount(
                json.readValue(row.config(), new TypeReference<Map<String, Thresholds>>() {}));
        case "blocked_instrument" ->
            new RiskRule.BlockedInstrument(json.readValue(row.config(), Blocked.class).tokens());
        case "merchant_level" -> new RiskRule.MerchantLevel();
        case "velocity" -> {
          var window = json.readValue(row.config(), Window.class);
          yield new RiskRule.Velocity(
              window.duration(), new Thresholds(window.reviewFrom(), window.declineFrom()));
        }
        case "repeated_attempts" -> {
          var window = json.readValue(row.config(), Window.class);
          yield new RiskRule.RepeatedAttempts(window.duration(), window.reviewFrom());
        }
        default -> throw new IllegalStateException("Unknown risk rule " + row.key());
      };
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Risk rule " + row.key() + " is misconfigured", e);
    }
  }
}
