package com.example.processor.adapter.outbound.messaging;

import com.example.platform.messaging.Outbox;
import com.example.processor.application.OperationEvents;
import com.example.processor.application.OperationStore;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class OutboxOperationEvents implements OperationEvents {

  record OutcomeUnknown(UUID operationId, UUID paymentId) {}

  record Completed(
      UUID operationId,
      UUID paymentId,
      String outcome,
      String providerReference,
      String providerResponseCode) {}

  private final Outbox outbox;
  private final Clock clock;

  OutboxOperationEvents(Outbox outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  @Override
  public void outcomeUnknown(OperationStore.Claimed claim) {
    UUID id = claim.charge().operationId();
    append(
        "processor.operation.unknown",
        id,
        claim.version(),
        claim.requestedByEvent(),
        new OutcomeUnknown(id, claim.charge().paymentId()));
  }

  @Override
  public void completed(OperationStore.Finished result, UUID cause) {
    append(
        "processor.operation.completed",
        result.operationId(),
        result.version(),
        cause,
        new Completed(
            result.operationId(),
            result.paymentId(),
            result.status().name(),
            result.reference(),
            result.code()));
  }

  private void append(String type, UUID operationId, long version, UUID cause, Object data) {
    outbox.append(
        new Outbox.Event(
            "processor.events.v1",
            type,
            1,
            "ProcessorOperation",
            operationId,
            version,
            cause,
            clock.instant(),
            data));
  }
}
