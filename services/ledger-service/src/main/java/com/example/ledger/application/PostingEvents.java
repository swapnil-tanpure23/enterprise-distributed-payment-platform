package com.example.ledger.application;

import com.example.ledger.domain.model.Journal;
import java.util.UUID;

/** Reports to Payment Service as part of the current transaction. */
public interface PostingEvents {

  /** May be sent repeatedly for one journal. */
  void completed(Journal journal, UUID cause);
}
