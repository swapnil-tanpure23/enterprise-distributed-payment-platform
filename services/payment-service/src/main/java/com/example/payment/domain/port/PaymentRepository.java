package com.example.payment.domain.port;

import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.PaymentStatus;
import com.example.payment.domain.model.StateTransition;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads on behalf of a merchant take the merchant, so that no caller can forget tenant isolation.
 */
public interface PaymentRepository {

  /** Position after the last payment of a page. */
  record Cursor(Instant createdAt, UUID id) {}

  /** Null fields do not filter. */
  record Filter(
      String merchantReference,
      PaymentStatus status,
      Instant createdFrom,
      Instant createdTo,
      Cursor after) {}

  /** Fails with DUPLICATE_MERCHANT_REFERENCE when the merchant already used the reference. */
  void insert(Payment payment);

  /** Fails with CONCURRENT_MODIFICATION when the stored version has moved on. */
  void update(Payment payment);

  Optional<Payment> find(UUID merchantId, UUID paymentId);

  /** Locks the payment until the current transaction ends. */
  Optional<Payment> findForUpdate(UUID merchantId, UUID paymentId);

  /** For work the platform does itself, never for a merchant's request. Locks like the above. */
  Optional<Payment> findForUpdate(UUID paymentId);

  /** Newest first. */
  List<Payment> search(UUID merchantId, Filter filter, int limit);

  List<StateTransition> transitions(UUID merchantId, UUID paymentId);
}
