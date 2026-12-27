package com.example.notification.adapter.inbound.kafka;

import com.example.notification.application.DeliveryService;
import com.example.notification.application.WebhookBody;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.PublicId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Turns status changes into webhooks. Merchants get public IDs and never our event format. */
@Component
class StatusListener {

  /** Also the consumer group. */
  static final String ID = "notification-service.webhooks";

  /** {@code refundId} is null for a payment. */
  record StatusChanged(
      UUID paymentId,
      UUID refundId,
      UUID merchantId,
      String merchantReference,
      String status,
      String failureCode,
      long amountMinor,
      String currency) {}

  private final EventCodec codec;
  private final DeliveryService deliveries;

  StatusListener(EventCodec codec, DeliveryService deliveries) {
    this.codec = codec;
    this.deliveries = deliveries;
  }

  @KafkaListener(
      id = ID,
      topics = {"payment.events.v1", "refund.events.v1"})
  void onMessage(ConsumerRecord<String, String> message) {
    EventEnvelope event = codec.read(message.value());
    CorrelationId.runWith(event.correlationId(), () -> handle(event));
  }

  private void handle(EventEnvelope event) {
    String subject =
        switch (event.eventType()) {
          case "payment.status.changed" -> "payment";
          case "refund.status.changed" -> "refund";
          default -> null; // Not for merchants.
        };
    if (subject != null) {
      var change = codec.data(event, StatusChanged.class);
      String type = subject + "." + outcome(change.status());
      deliveries.enqueue(
          event.eventId(),
          change.merchantId(),
          new WebhookBody(type, event.occurredAt(), data(change)));
    }
  }

  private static String outcome(String status) {
    return switch (status) {
      case "FAILED_REQUIRES_REVIEW" -> "requires_review";
      case "CAPTURED" -> "captured";
      case "SUCCEEDED" -> "succeeded";
      case "DECLINED" -> "declined";
      case "CANCELLED" -> "cancelled";
      default -> throw new IllegalStateException("No webhook for status " + status);
    };
  }

  private static Map<String, Object> data(StatusChanged change) {
    Map<String, Object> data = new LinkedHashMap<>();
    if (change.refundId() != null) {
      data.put("refundId", PublicId.REFUND.encode(change.refundId()));
    }
    data.put("paymentId", PublicId.PAYMENT.encode(change.paymentId()));
    data.put("merchantReference", change.merchantReference());
    data.put("status", change.status());
    if (change.failureCode() != null) {
      data.put("failureCode", change.failureCode());
    }
    data.put("amount", change.amountMinor());
    data.put("currency", change.currency());
    return data;
  }
}
