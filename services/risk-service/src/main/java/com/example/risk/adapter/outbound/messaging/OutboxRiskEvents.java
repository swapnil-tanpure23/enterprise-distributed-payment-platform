package com.example.risk.adapter.outbound.messaging;

import com.example.platform.messaging.Outbox;
import com.example.risk.application.RiskEvents;
import com.example.risk.domain.model.Assessment;
import com.example.risk.domain.model.Decision;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class OutboxRiskEvents implements RiskEvents {

  record Evaluated(
      UUID paymentId, String decision, List<String> reasonCodes, String ruleSetVersion) {}

  record Reviewed(UUID paymentId, String decision) {}

  private final Outbox outbox;
  private final Clock clock;

  OutboxRiskEvents(Outbox outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  @Override
  public void evaluated(UUID paymentId, Assessment assessment, UUID cause) {
    append(
        "risk.evaluation.completed",
        paymentId,
        0,
        cause,
        new Evaluated(
            paymentId,
            assessment.decision().name(),
            assessment.reasonCodes(),
            assessment.ruleSetVersion()));
  }

  @Override
  public void reviewed(UUID paymentId, Decision decision, UUID cause) {
    append("risk.review.completed", paymentId, 1, cause, new Reviewed(paymentId, decision.name()));
  }

  private void append(String type, UUID paymentId, long version, UUID cause, Object data) {
    outbox.append(
        new Outbox.Event(
            "risk.events.v1",
            type,
            1,
            "RiskDecision",
            paymentId,
            version,
            cause,
            clock.instant(),
            data));
  }
}
