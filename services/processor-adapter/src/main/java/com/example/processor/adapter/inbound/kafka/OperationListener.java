package com.example.processor.adapter.inbound.kafka;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.processor.application.OperationService;
import com.example.processor.domain.model.Charge;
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
    if (!"processor.operation.requested".equals(event.eventType())) {
      // Unlike an event, a command must not be skipped: someone waits for its result.
      throw new IllegalStateException("Unsupported command " + event.eventType());
    }
    Charge charge = codec.data(event, Charge.class);
    CorrelationId.runWith(event.correlationId(), () -> operations.request(event.eventId(), charge));
  }
}
