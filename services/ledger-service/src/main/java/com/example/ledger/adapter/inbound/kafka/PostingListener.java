package com.example.ledger.adapter.inbound.kafka;

import com.example.ledger.application.PostingService;
import com.example.ledger.application.PostingService.Capture;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Failures are left to the shared error handler, which retries or dead-letters the message. */
@Component
class PostingListener {

  /** Also the consumer group. */
  static final String ID = "ledger-service.posting";

  private final EventCodec codec;
  private final PostingService postings;

  PostingListener(EventCodec codec, PostingService postings) {
    this.codec = codec;
    this.postings = postings;
  }

  @KafkaListener(id = ID, topics = "ledger.commands.v1")
  void onMessage(ConsumerRecord<String, String> message) {
    EventEnvelope event = codec.read(message.value());
    if (!"ledger.posting.requested".equals(event.eventType())) {
      // Unlike an event, a command must not be skipped: someone waits for its result.
      throw new IllegalStateException("Unsupported command " + event.eventType());
    }
    // The schema allows PAYMENT_CAPTURE only, so any other posting type is dead-lettered here.
    Capture capture = codec.data(event, Capture.class);
    CorrelationId.runWith(
        event.correlationId(),
        () -> postings.postCapture(event.eventId(), event.producer(), capture));
  }
}
