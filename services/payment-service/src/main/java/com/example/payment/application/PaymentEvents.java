package com.example.payment.application;

import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.Refund;
import java.util.UUID;

/** Tells other services about payments as part of the current transaction. */
public interface PaymentEvents {

  void created(Payment payment);

  /** May be sent repeatedly for one payment. */
  void requestRiskEvaluation(Payment payment);

  /**
   * May be sent repeatedly with the same operation ID, which stands for one charge.
   *
   * @param cause the event that led to this, or null
   */
  void requestCharge(Payment payment, UUID operationId, UUID cause);

  /**
   * Asks the ledger to record a captured payment. May be sent repeatedly with the same operation
   * ID, which stands for one journal.
   *
   * @param cause the event that led to this, or null
   */
  void requestLedgerPosting(Payment payment, UUID operationId, UUID cause);

  /**
   * Reports that a payment reached a state that merchants act on.
   *
   * @param cause the event that led to this, or null
   */
  void statusChanged(Payment payment, UUID cause);

  /** May be sent repeatedly for one refund. */
  void requestRefund(Refund refund, Payment payment);

  /**
   * Asks the ledger to record a refund. May be sent repeatedly for one refund.
   *
   * @param cause the event that led to this, or null
   */
  void requestRefundPosting(Refund refund, UUID cause);

  void refundStatusChanged(Refund refund, long version, Payment payment, UUID cause);
}
