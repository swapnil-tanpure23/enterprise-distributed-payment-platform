package com.example.risk.domain.policy;

import com.example.risk.domain.model.RiskLevel;
import java.time.Duration;

/** What is known about the payment's surroundings at the time it was requested. */
public interface RiskSignals {

  /** The merchant's payments within the window, this one included. */
  long merchantPayments(Duration window);

  /** Payments of the same merchant, amount and instrument within the window, this one included. */
  long sameAttempts(Duration window);

  RiskLevel merchantLevel();
}
