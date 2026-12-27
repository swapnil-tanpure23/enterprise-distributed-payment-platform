package com.example.reconciliation.adapter.outbound.messaging;

import com.example.platform.messaging.Outbox;
import com.example.reconciliation.application.Resolutions;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.Operation.Outcome;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class OutboxResolutions implements Resolutions {

  record Resolution(
      UUID operationId,
      UUID paymentId,
      Outcome outcome,
      String providerReference,
      long amountMinor,
      String currency) {}

  private final Outbox outbox;
  private final Clock clock;

  OutboxResolutions(Outbox outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  @Override
  public void request(Operation operation, Outcome outcome, String providerReference) {
    outbox.append(
        new Outbox.Event(
            "processor.commands.v1",
            "processor.resolution.requested",
            1,
            "ProcessorOperation",
            operation.id(),
            0,
            null,
            clock.instant(),
            new Resolution(
                operation.id(),
                operation.paymentId(),
                outcome,
                providerReference,
                operation.amountMinor(),
                operation.currency())));
  }
}
