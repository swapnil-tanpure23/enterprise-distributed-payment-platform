package com.example.reconciliation.application;

import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.Operation.Outcome;

/** Asks the Processor Adapter, which owns operations, to record an outcome. */
public interface Resolutions {

  /** {@code providerReference} is null if the provider never executed the operation. */
  void request(Operation operation, Outcome outcome, String providerReference);
}
