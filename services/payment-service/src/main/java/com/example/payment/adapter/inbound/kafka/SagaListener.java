package com.example.payment.adapter.inbound.kafka;

import com.example.payment.application.PaymentSagaService;
import com.example.payment.application.PaymentSagaService.OperationResult;
import com.example.payment.application.PaymentSagaService.RiskDecision;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Brings the answers of other services to the saga. */
@Component
class SagaListener {

  /** Also the consumer group. */
  static final String ID = "payment-service.saga";

  record RiskEvaluated(UUID paymentId, RiskDecision decision) {}

  record OutcomeUnknown(UUID operationId, UUID paymentId) {}

  record LedgerPosted(UUID operationId, UUID paymentId) {}

  private final EventCodec codec;
  private final PaymentSagaService saga;

  SagaListener(EventCodec codec, PaymentSagaService saga) {
    this.codec = codec;
    this.saga = saga;
  }

  @KafkaListener(
      id = ID,
      topics = {"risk.events.v1", "processor.events.v1", "ledger.events.v1"})
  void onMessage(ConsumerRecord<String, String> message) {
    EventEnvelope event = codec.read(message.value());
    CorrelationId.runWith(event.correlationId(), () -> handle(event));
  }

  private void handle(EventEnvelope event) {
    switch (event.eventType()) {
      case "risk.evaluation.completed" -> {
        var data = codec.data(event, RiskEvaluated.class);
        saga.riskEvaluated(event.eventId(), data.paymentId(), data.decision());
      }
      case "risk.review.completed" -> {
        var data = codec.data(event, RiskEvaluated.class);
        saga.riskReviewed(
            event.eventId(), data.paymentId(), data.decision() == RiskDecision.APPROVE);
      }
      case "processor.operation.unknown" -> {
        var data = codec.data(event, OutcomeUnknown.class);
        saga.providerOutcomeUnknown(event.eventId(), data.paymentId(), data.operationId());
      }
      case "processor.operation.completed" ->
          saga.operationCompleted(event.eventId(), codec.data(event, OperationResult.class));
      case "ledger.posting.completed" -> {
        var data = codec.data(event, LedgerPosted.class);
        saga.ledgerPosted(event.eventId(), data.paymentId(), data.operationId());
      }
      default -> {} // Added later by its producer, and not needed here.
    }
  }
}
