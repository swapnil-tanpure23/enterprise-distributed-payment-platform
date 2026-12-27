package com.example.payment.application;

import com.example.payment.domain.model.Refund;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable refunds. Change them only while holding the payment's row lock. */
public interface RefundStore {

  /** What is still expected. {@code nextRequestAt} is null while no answer is. */
  record Progress(int requestsSent, Instant nextRequestAt) {}

  record Stored(Refund refund, long version, Progress progress) {}

  void insert(Refund refund, Progress progress);

  /** Saves the refund, and a transition if its status changed. */
  void update(Refund refund, Progress progress);

  /** For work the platform does itself, never for a merchant's request. */
  Optional<Stored> find(UUID refundId);

  Optional<Refund> find(UUID merchantId, UUID paymentId, UUID refundId);

  /** Newest first. */
  List<Refund> list(UUID merchantId, UUID paymentId, int limit);

  /** Refunds whose answer is overdue, longest first. */
  List<UUID> overdue(Instant now, int limit);
}
