package com.example.risk.adapter.inbound.kafka;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.risk.application.EvaluationService;
import com.example.risk.domain.model.PaymentToAssess;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Failures are left to the shared error handler, which retries or dead-letters the message. */
@Component
class EvaluationListener {

  /** Also the consumer group. */
  static final String ID = "risk-service.evaluation";

  private final EventCodec codec;
  private final EvaluationService evaluations;

  EvaluationListener(EventCodec codec, EvaluationService evaluations) {
    this.codec = codec;
    this.evaluations = evaluations;
  }

  @KafkaListener(id = ID, topics = "risk.commands.v1")
  void onMessage(ConsumerRecord<String, String> message) {
    EventEnvelope event = codec.read(message.value());
    if (!"risk.evaluation.requested".equals(event.eventType())) {
      return; // Added later by its producer, and not needed here.
    }
    PaymentToAssess payment = codec.data(event, PaymentToAssess.class);
    CorrelationId.runWith(
        event.correlationId(), () -> evaluations.evaluate(event.eventId(), payment));
  }
}
