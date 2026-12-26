package com.example.risk.domain.port;

import com.example.risk.domain.model.Assessment;
import com.example.risk.domain.model.Decision;
import com.example.risk.domain.model.PaymentToAssess;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Risk decisions and the reviews that follow some of them. */
public interface Decisions {

  record Decided(PaymentToAssess payment, Assessment assessment, Instant decidedAt) {}

  record Review(Decision decision, String note, String reviewedBy, Instant reviewedAt) {}

  void insert(PaymentToAssess payment, Assessment assessment, Instant now);

  Optional<Decided> find(UUID paymentId);

  /** Locks the decision until the current transaction ends. */
  Optional<Decided> findForUpdate(UUID paymentId);

  void insertReview(UUID paymentId, Review review);

  Optional<Review> findReview(UUID paymentId);

  /** Payments waiting for an analyst, longest first. */
  List<Decided> awaitingReview(int limit);
}
