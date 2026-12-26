package com.example.payment.adapter.inbound.schedule;

import com.example.payment.application.PaymentSagaService;
import java.util.UUID;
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

  OverdueAnswers(PaymentSagaService saga) {
    this.saga = saga;
  }

  @Scheduled(fixedDelayString = "${app.saga.poll-interval}")
  void askAgain() {
    try {
      for (UUID paymentId : saga.overdue(BATCH)) {
        askAgain(paymentId);
      }
    } catch (RuntimeException e) {
      LOG.warn("Cannot look for overdue answers: {}", e.toString());
    }
  }

  private void askAgain(UUID paymentId) {
    try {
      saga.askAgain(paymentId);
    } catch (RuntimeException e) { // One broken payment must not hold up the others.
      LOG.error("Cannot ask again about payment {}", paymentId, e);
    }
  }
}
