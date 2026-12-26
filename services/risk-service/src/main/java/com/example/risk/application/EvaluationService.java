package com.example.risk.application;

import com.example.platform.messaging.Inbox;
import com.example.risk.domain.model.Assessment;
import com.example.risk.domain.model.PaymentToAssess;
import com.example.risk.domain.port.Decisions;
import com.example.risk.domain.port.PaymentHistory;
import com.example.risk.domain.port.RuleSets;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EvaluationService {

  private static final Logger LOG = LoggerFactory.getLogger(EvaluationService.class);
  private static final String CONSUMER = "evaluation";

  private final Inbox inbox;
  private final Decisions decisions;
  private final PaymentHistory history;
  private final RuleSets ruleSets;
  private final RiskEvents events;
  private final Clock clock;

  public EvaluationService(
      Inbox inbox,
      Decisions decisions,
      PaymentHistory history,
      RuleSets ruleSets,
      RiskEvents events,
      Clock clock) {
    this.inbox = inbox;
    this.decisions = decisions;
    this.history = history;
    this.ruleSets = ruleSets;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Decides once per payment. If Payment Service asks again, it gets the original answer, even if
   * the rules or the merchant's history have changed since.
   */
  @Transactional
  public void evaluate(UUID eventId, PaymentToAssess payment) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    UUID id = payment.paymentId();
    var earlier = decisions.find(id);
    if (earlier.isPresent()) {
      events.evaluated(id, earlier.get().assessment(), eventId);
      decisions.findReview(id).ifPresent(r -> events.reviewed(id, r.decision(), eventId));
      return;
    }
    Assessment assessment = ruleSets.active().assess(payment, history.count(payment));
    decisions.insert(payment, assessment, clock.instant());
    events.evaluated(id, assessment, eventId);
    LOG.info(
        "Payment {}: {} {} under rules {}",
        id,
        assessment.decision(),
        assessment.reasonCodes(),
        assessment.ruleSetVersion());
  }
}
