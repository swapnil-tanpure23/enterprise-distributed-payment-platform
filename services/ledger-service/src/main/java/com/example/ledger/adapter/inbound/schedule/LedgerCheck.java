package com.example.ledger.adapter.inbound.schedule;

import com.example.ledger.application.LedgerQueryService;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Regularly proves that the ledger balances. Repairs nothing: a person must find out why first. */
@Component
class LedgerCheck {

  private static final Logger LOG = LoggerFactory.getLogger(LedgerCheck.class);

  private final LedgerQueryService ledger;
  private final AtomicLong unbalancedJournals;
  private final AtomicLong wrongBalances;

  LedgerCheck(LedgerQueryService ledger, MeterRegistry meters) {
    this.ledger = ledger;
    this.unbalancedJournals = meters.gauge("ledger.unbalanced.journals", new AtomicLong());
    this.wrongBalances = meters.gauge("ledger.wrong.balances", new AtomicLong());
  }

  @Scheduled(fixedDelayString = "${app.ledger.check-interval}")
  void check() {
    try {
      var result = ledger.check();
      unbalancedJournals.set(result.unbalancedJournals());
      wrongBalances.set(result.wrongBalances());
      if (!result.passed()) {
        LOG.error("The ledger check failed: {}", result);
      }
    } catch (RuntimeException e) {
      LOG.warn("Cannot check the ledger: {}", e.toString());
    }
  }
}
