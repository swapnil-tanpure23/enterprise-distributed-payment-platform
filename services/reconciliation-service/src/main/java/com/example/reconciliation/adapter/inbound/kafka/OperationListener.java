package com.example.reconciliation.adapter.inbound.kafka;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.reconciliation.application.MatchingService;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.Operation.Outcome;
import com.example.reconciliation.domain.model.Operation.Type;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class OperationListener {

  /** Also the consumer group. */
  static final String ID = "reconciliation-service.operations";

  record Completed(
      UUID operationId,
      UUID paymentId,
      Type operationType,
      Outcome outcome,
      String providerReference,
      Long amountMinor,
      String currency,
      String requestedAt,
      String completedAt) {

    /** Events from before reconciliation existed do not say enough. */
    boolean isComparable() {
      return operationType != null
          && amountMinor != null
          && currency != null
          && requestedAt != null
          && completedAt != null;
    }

    Operation operation() {
      return new Operation(
          operationId,
          paymentId,
          operationType,
          outcome,
          providerReference,
          amountMinor,
          currency,
          Instant.parse(requestedAt).truncatedTo(ChronoUnit.MICROS),
          Instant.parse(completedAt).truncatedTo(ChronoUnit.MICROS));
    }
  }

  private final EventCodec codec;
  private final MatchingService matching;

  OperationListener(EventCodec codec, MatchingService matching) {
    this.codec = codec;
    this.matching = matching;
  }

  @KafkaListener(id = ID, topics = "processor.events.v1")
  void onMessage(ConsumerRecord<String, String> message) {
    EventEnvelope event = codec.read(message.value());
    if (!"processor.operation.completed".equals(event.eventType())) {
      return; // Only the end of an operation can be compared.
    }
    var completed = codec.data(event, Completed.class);
    if (completed.isComparable()) {
      CorrelationId.runWith(
          event.correlationId(),
          () -> matching.operationCompleted(event.eventId(), completed.operation()));
    }
  }
}
