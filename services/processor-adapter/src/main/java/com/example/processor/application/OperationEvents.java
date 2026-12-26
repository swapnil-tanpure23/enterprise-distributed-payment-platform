package com.example.processor.application;

import java.util.UUID;

/** Reports to Payment Service as part of the current transaction. */
public interface OperationEvents {

  void outcomeUnknown(OperationStore.Claimed claim);

  /** May be sent repeatedly for one operation. */
  void completed(OperationStore.Finished result, UUID cause);
}
