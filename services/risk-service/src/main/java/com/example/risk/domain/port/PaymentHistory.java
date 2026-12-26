package com.example.risk.domain.port;

import com.example.risk.domain.model.PaymentToAssess;
import com.example.risk.domain.policy.RiskSignals;

/** Durable record of what merchants have been doing. */
public interface PaymentHistory {

  /**
   * Counts the payment and returns its signals. Payments a merchant makes in the same minute wait
   * for each other here until their transactions end, so a burst cannot slip past the counts. Not
   * idempotent: each call counts again.
   */
  RiskSignals count(PaymentToAssess payment);
}
