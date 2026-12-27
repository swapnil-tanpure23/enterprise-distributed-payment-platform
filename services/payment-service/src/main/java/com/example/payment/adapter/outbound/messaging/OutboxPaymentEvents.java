package com.example.payment.adapter.outbound.messaging;

import com.example.payment.application.PaymentEvents;
import com.example.payment.domain.model.Payment;
import com.example.payment.domain.model.Refund;
import com.example.platform.messaging.Outbox;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class OutboxPaymentEvents implements PaymentEvents {

  /** Leaves out the payment token, reference and description, which no consumer needs. */
  record PaymentCreated(
      UUID paymentId, UUID merchantId, long amountMinor, String currency, String captureMode) {}

  record RiskEvaluationRequested(
      UUID paymentId,
      UUID merchantId,
      long amountMinor,
      String currency,
      String paymentMethodToken,
      Instant requestedAt) {}

  record ProcessorOperationRequested(
      UUID operationId,
      UUID paymentId,
      String operationType,
      long amountMinor,
      String currency,
      @JsonInclude(JsonInclude.Include.NON_NULL) String paymentMethodToken,
      @JsonInclude(JsonInclude.Include.NON_NULL) String chargeReference) {}

  record LedgerPostingRequested(
      UUID operationId,
      UUID paymentId,
      UUID merchantId,
      String postingType,
      long amountMinor,
      String currency) {}

  /** The reference is the merchant's own, which lets it recognise the payment. */
  record PaymentStatusChanged(
      UUID paymentId,
      UUID merchantId,
      String merchantReference,
      String status,
      String failureCode,
      long amountMinor,
      String currency) {}

  record RefundStatusChanged(
      UUID refundId,
      UUID paymentId,
      UUID merchantId,
      String merchantReference,
      String status,
      String failureCode,
      long amountMinor,
      String currency) {}

  private final Outbox outbox;
  private final Clock clock;

  OutboxPaymentEvents(Outbox outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  @Override
  public void created(Payment payment) {
    var d = payment.details();
    outbox.append(
        new Outbox.Event(
            "payment.events.v1",
            "payment.created",
            1,
            "Payment",
            d.id(),
            payment.version(),
            null,
            d.createdAt(),
            new PaymentCreated(
                d.id(),
                d.merchantId(),
                d.money().amountMinor(),
                d.money().currency().name(),
                d.captureMode().name())));
  }

  @Override
  public void requestRiskEvaluation(Payment payment) {
    var d = payment.details();
    outbox.append(
        new Outbox.Event(
            "risk.commands.v1",
            "risk.evaluation.requested",
            1,
            "Payment",
            d.id(),
            payment.version(),
            null,
            clock.instant(),
            new RiskEvaluationRequested(
                d.id(),
                d.merchantId(),
                d.money().amountMinor(),
                d.money().currency().name(),
                d.paymentMethodToken(),
                d.createdAt())));
  }

  @Override
  public void requestCharge(Payment payment, UUID operationId, UUID cause) {
    var d = payment.details();
    outbox.append(
        new Outbox.Event(
            "processor.commands.v1",
            "processor.operation.requested",
            1,
            "ProcessorOperation",
            operationId,
            0,
            cause,
            clock.instant(),
            new ProcessorOperationRequested(
                operationId,
                d.id(),
                "CHARGE",
                d.money().amountMinor(),
                d.money().currency().name(),
                d.paymentMethodToken(),
                null)));
  }

  @Override
  public void requestLedgerPosting(Payment payment, UUID operationId, UUID cause) {
    var d = payment.details();
    outbox.append(
        new Outbox.Event(
            "ledger.commands.v1",
            "ledger.posting.requested",
            1,
            "LedgerPosting",
            operationId,
            0,
            cause,
            clock.instant(),
            new LedgerPostingRequested(
                operationId,
                d.id(),
                d.merchantId(),
                "PAYMENT_CAPTURE",
                d.money().amountMinor(),
                d.money().currency().name())));
  }

  @Override
  public void statusChanged(Payment payment, UUID cause) {
    var d = payment.details();
    outbox.append(
        new Outbox.Event(
            "payment.events.v1",
            "payment.status.changed",
            1,
            "Payment",
            d.id(),
            payment.version() + 1,
            cause,
            payment.updatedAt(),
            new PaymentStatusChanged(
                d.id(),
                d.merchantId(),
                d.merchantReference(),
                payment.status().name(),
                payment.failureCode(),
                d.money().amountMinor(),
                d.money().currency().name())));
  }

  @Override
  public void requestRefund(Refund refund, Payment payment) {
    var d = refund.details();
    outbox.append(
        new Outbox.Event(
            "processor.commands.v1",
            "processor.operation.requested",
            1,
            "ProcessorOperation",
            d.id(),
            0,
            null,
            clock.instant(),
            new ProcessorOperationRequested(
                d.id(),
                d.paymentId(),
                "REFUND",
                d.money().amountMinor(),
                d.money().currency().name(),
                null,
                payment.providerReference())));
  }

  @Override
  public void requestRefundPosting(Refund refund, UUID cause) {
    var d = refund.details();
    outbox.append(
        new Outbox.Event(
            "ledger.commands.v1",
            "ledger.posting.requested",
            1,
            "LedgerPosting",
            d.id(),
            0,
            cause,
            clock.instant(),
            new LedgerPostingRequested(
                d.id(),
                d.paymentId(),
                d.merchantId(),
                "REFUND",
                d.money().amountMinor(),
                d.money().currency().name())));
  }

  @Override
  public void refundStatusChanged(Refund refund, long version, Payment payment, UUID cause) {
    var d = refund.details();
    outbox.append(
        new Outbox.Event(
            "refund.events.v1",
            "refund.status.changed",
            1,
            "Refund",
            d.id(),
            version,
            cause,
            refund.updatedAt(),
            new RefundStatusChanged(
                d.id(),
                d.paymentId(),
                d.merchantId(),
                payment.details().merchantReference(),
                refund.status().name(),
                refund.failureCode(),
                d.money().amountMinor(),
                d.money().currency().name())));
  }
}
