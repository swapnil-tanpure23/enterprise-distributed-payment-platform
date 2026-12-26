package com.example.risk.application;

import com.example.risk.domain.model.Assessment;
import com.example.risk.domain.model.Decision;
import java.util.UUID;

/** Reports to Payment Service as part of the current transaction. Any of these may be repeated. */
public interface RiskEvents {

  void evaluated(UUID paymentId, Assessment assessment, UUID cause);

  /**
   * @param cause the event that led to this, or null when an analyst did
   */
  void reviewed(UUID paymentId, Decision decision, UUID cause);
}
