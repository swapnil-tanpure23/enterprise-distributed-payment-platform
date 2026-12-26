package com.example.payment.application;

import com.example.payment.domain.exception.PaymentException;
import com.example.payment.domain.model.StateTransition;
import com.example.payment.domain.port.PaymentRepository;
import com.example.payment.domain.port.PaymentRepository.Cursor;
import com.example.payment.domain.port.PaymentRepository.Filter;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class PaymentQueryService {

  /** {@code next} is null on the last page. */
  public record Page(List<PaymentView> items, Cursor next) {}

  private final PaymentRepository payments;

  public PaymentQueryService(PaymentRepository payments) {
    this.payments = payments;
  }

  public PaymentView get(UUID merchantId, UUID paymentId) {
    return payments
        .find(merchantId, paymentId)
        .map(PaymentView::of)
        .orElseThrow(PaymentQueryService::paymentNotFound);
  }

  public Page search(UUID merchantId, Filter filter, int limit) {
    // One extra row tells us whether another page exists.
    List<PaymentView> found =
        payments.search(merchantId, filter, limit + 1).stream().map(PaymentView::of).toList();
    if (found.size() <= limit) {
      return new Page(found, null);
    }
    PaymentView last = found.get(limit - 1);
    return new Page(found.subList(0, limit), new Cursor(last.createdAt(), last.id()));
  }

  public List<StateTransition> history(UUID merchantId, UUID paymentId) {
    List<StateTransition> transitions = payments.transitions(merchantId, paymentId);
    if (transitions.isEmpty()) {
      throw paymentNotFound();
    }
    return transitions;
  }

  /** The same answer for "absent" and "another merchant's", so IDs cannot be probed. */
  public static PaymentException paymentNotFound() {
    return new PaymentException(
        PaymentException.Reason.PAYMENT_NOT_FOUND, "No such payment exists.");
  }
}
