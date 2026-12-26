package com.example.payment.adapter.outbound.messaging;

import com.example.payment.application.PaymentEvents;
import com.example.payment.domain.model.Payment;
import com.example.platform.messaging.Outbox;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class OutboxPaymentEvents implements PaymentEvents {

  /** Leaves out the payment token, reference and description, which no consumer needs. */
  record PaymentCreated(
      UUID paymentId, UUID merchantId, long amountMinor, String currency, String captureMode) {}

  private static final String TOPIC = "payment.events.v1";

  private final Outbox outbox;

  OutboxPaymentEvents(Outbox outbox) {
    this.outbox = outbox;
  }

  @Override
  public void created(Payment payment) {
    var d = payment.details();
    outbox.append(
        new Outbox.Event(
            TOPIC,
            "payment.created",
            1,
            "Payment",
            d.id(),
            payment.version(),
            null,
            d.createdAt(),
            new PaymentCreated(
                d.id(),
                d.merchantId(),
                d.money().amountMinor(),
                d.money().currency().name(),
                d.captureMode().name())));
  }
}
