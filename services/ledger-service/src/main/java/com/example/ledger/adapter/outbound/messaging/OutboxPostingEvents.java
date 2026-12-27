package com.example.ledger.adapter.outbound.messaging;

import com.example.ledger.application.PostingEvents;
import com.example.ledger.domain.model.Journal;
import com.example.platform.messaging.Outbox;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class OutboxPostingEvents implements PostingEvents {

  record Completed(UUID operationId, UUID paymentId, UUID journalId, String postingType) {}

  private final Outbox outbox;
  private final Clock clock;

  OutboxPostingEvents(Outbox outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  @Override
  public void completed(Journal journal, UUID cause) {
    outbox.append(
        new Outbox.Event(
            "ledger.events.v1",
            "ledger.posting.completed",
            1,
            "LedgerPosting",
            journal.operationId(),
            1,
            cause,
            clock.instant(),
            new Completed(
                journal.operationId(), journal.paymentId(), journal.id(), journal.type().name())));
  }
}
