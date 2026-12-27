package com.example.payment.adapter.inbound.rest;

import com.example.payment.adapter.inbound.rest.PaymentDtos.CreateRefundRequest;
import com.example.payment.adapter.inbound.rest.PaymentDtos.RefundList;
import com.example.payment.adapter.inbound.rest.PaymentDtos.RefundResponse;
import com.example.payment.application.RefundService;
import com.example.platform.kernel.PublicId;
import com.example.platform.merchant.MerchantProfile;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments/{paymentId}/refunds")
class RefundController {

  private final RefundService refunds;
  private final MeterRegistry meters;

  RefundController(RefundService refunds, MeterRegistry meters) {
    this.refunds = refunds;
    this.meters = meters;
  }

  @PostMapping
  ResponseEntity<RefundResponse> create(
      @AuthenticationPrincipal MerchantProfile merchant,
      @RequestHeader(PaymentController.IDEMPOTENCY_KEY)
          @Pattern(regexp = PaymentController.KEY_PATTERN)
          String idempotencyKey,
      @PathVariable String paymentId,
      @Valid @RequestBody CreateRefundRequest request) {
    var result =
        refunds.create(
            merchant,
            PaymentController.id(paymentId),
            request.amount(),
            request.reason(),
            idempotencyKey);
    String replayed = Boolean.toString(result.replayed());
    meters.counter("payments.commands", "operation", "refund", "replayed", replayed).increment();
    return ResponseEntity.status(result.responseStatus())
        .header(PaymentController.REPLAYED, replayed)
        .body(RefundResponse.from(result.body()));
  }

  @GetMapping
  RefundList list(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String paymentId) {
    return new RefundList(
        refunds.list(merchant.id(), PaymentController.id(paymentId)).stream()
            .map(RefundResponse::from)
            .toList());
  }

  @GetMapping("/{refundId}")
  RefundResponse get(
      @AuthenticationPrincipal MerchantProfile merchant,
      @PathVariable String paymentId,
      @PathVariable String refundId) {
    return RefundResponse.from(
        refunds.get(
            merchant.id(),
            PaymentController.id(paymentId),
            PublicId.REFUND.decode(refundId).orElseThrow(RefundService::refundNotFound)));
  }
}
