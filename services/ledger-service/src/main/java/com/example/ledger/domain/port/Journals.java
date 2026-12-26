package com.example.ledger.domain.port;

import com.example.ledger.domain.model.Journal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Posted journals. They can be added and read, and nothing else. */
public interface Journals {

  /** Returns false, adding nothing, if the operation was posted before. */
  boolean insert(Journal journal);

  Optional<Journal> findByOperation(UUID operationId);

  /** Oldest first. */
  List<Journal> findByPayment(UUID paymentId);
}
