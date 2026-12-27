package com.example.processor.adapter.inbound.kafka;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.processor.application.OperationService;
import com.example.processor.application.OperationService.Resolution;
import com.example.processor.domain.model.Operation;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Only stores requests. Workers call the provider, so a slow provider cannot block the topic. */
@Component
class OperationListener {

  /** Also the consumer group. */
  static final String ID = "processor-adapter.operations";

  private final EventCodec codec;
  private final OperationService operations;

  OperationListener(EventCodec codec, OperationService operations) {
    this.codec = codec;
    this.operations = operations;
  }

  @KafkaListener(id = ID, topics = "processor.commands.v1")
  void onMessage(ConsumerRecord<String, String> message) {
    EventEnvelope event = codec.read(message.value());
    CorrelationId.runWith(event.correlationId(), () -> handle(event));
  }

  private void handle(EventEnvelope event) {
    switch (event.eventType()) {
      case "processor.operation.requested" ->
          operations.request(event.eventId(), codec.data(event, Operation.class));
      case "processor.resolution.requested" ->
          operations.resolve(event.eventId(), codec.data(event, Resolution.class));
      // Unlike an event, a command must not be skipped: someone waits for its result.
      default -> throw new IllegalStateException("Unsupported command " + event.eventType());
    }
  }
}
