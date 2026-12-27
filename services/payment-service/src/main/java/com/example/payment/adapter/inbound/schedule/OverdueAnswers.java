package com.example.payment.adapter.inbound.schedule;

import com.example.payment.application.PaymentSagaService;
import com.example.payment.application.RefundService;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Asks again when another service has not answered in time, for example because its answer was
 * dead-lettered.
 */
@Component
class OverdueAnswers {

  private static final Logger LOG = LoggerFactory.getLogger(OverdueAnswers.class);
  private static final int BATCH = 100;

  private final PaymentSagaService saga;
  private final RefundService refunds;

  OverdueAnswers(PaymentSagaService saga, RefundService refunds) {
    this.saga = saga;
    this.refunds = refunds;
  }

  @Scheduled(fixedDelayString = "${app.saga.poll-interval}")
  void askAgain() {
    try {
      askAgain("payment", saga.overdue(BATCH), saga::askAgain);
      askAgain("refund", refunds.overdue(BATCH), refunds::askAgain);
    } catch (RuntimeException e) {
      LOG.warn("Cannot look for overdue answers: {}", e.toString());
    }
  }

  private static void askAgain(String kind, List<UUID> overdue, Consumer<UUID> ask) {
    for (UUID id : overdue) {
      try {
        ask.accept(id);
      } catch (RuntimeException e) { // One broken payment must not hold up the others.
        LOG.error("Cannot ask again about {} {}", kind, id, e);
      }
    }
  }
}
