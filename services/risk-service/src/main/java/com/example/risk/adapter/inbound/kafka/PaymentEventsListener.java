package com.example.risk.adapter.inbound.kafka;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.risk.application.VelocityService;
import com.example.risk.domain.model.AcceptedPayment;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Failures are left to the shared error handler, which retries or dead-letters the message. */
@Component
class PaymentEventsListener {

  /** Also the consumer group. */
  static final String ID = "risk-service.velocity";

  record PaymentCreated(UUID merchantId, long amountMinor, String currency) {}

  private final EventCodec codec;
  private final VelocityService velocity;
  private final MeterRegistry meters;

  PaymentEventsListener(EventCodec codec, VelocityService velocity, MeterRegistry meters) {
    this.codec = codec;
    this.velocity = velocity;
    this.meters = meters;
  }

  @KafkaListener(id = ID, topics = "payment.events.v1")
  void onMessage(ConsumerRecord<String, String> message) {
    EventEnvelope event = codec.read(message.value());
    if (!"payment.created".equals(event.eventType())) {
      return; // Other payment events do not affect velocity.
    }
    CorrelationId.runWith(event.correlationId(), () -> count(event));
  }

  private void count(EventEnvelope event) {
    PaymentCreated data = codec.data(event, PaymentCreated.class);
    boolean counted =
        velocity.count(
            event.eventId(),
            new AcceptedPayment(
                data.merchantId(), data.amountMinor(), data.currency(), event.occurredAt()));
    meters.counter("velocity.events", "result", counted ? "counted" : "duplicate").increment();
  }
}
