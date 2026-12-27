package com.example.payment.adapter.inbound.rest;

import com.example.payment.adapter.inbound.rest.PaymentDtos.CreatePaymentRequest;
import com.example.payment.adapter.inbound.rest.PaymentDtos.PaymentPage;
import com.example.payment.adapter.inbound.rest.PaymentDtos.PaymentResponse;
import com.example.payment.adapter.inbound.rest.PaymentDtos.TransitionList;
import com.example.payment.adapter.inbound.rest.PaymentDtos.TransitionResponse;
import com.example.payment.application.CommandResult;
import com.example.payment.application.PaymentCommandService;
import com.example.payment.application.PaymentCommandService.CreatePayment;
import com.example.payment.application.PaymentQueryService;
import com.example.payment.application.PaymentView;
import com.example.payment.domain.model.Money;
import com.example.payment.domain.model.PaymentStatus;
import com.example.payment.domain.port.PaymentRepository.Filter;
import com.example.platform.kernel.PublicId;
import com.example.platform.merchant.MerchantProfile;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController {

  static final String IDEMPOTENCY_KEY = "Idempotency-Key";
  static final String REPLAYED = "Idempotency-Replayed";
  static final String KEY_PATTERN = "[A-Za-z0-9._:-]{1,160}";

  private final PaymentCommandService commands;
  private final PaymentQueryService queries;
  private final MeterRegistry meters;

  PaymentController(
      PaymentCommandService commands, PaymentQueryService queries, MeterRegistry meters) {
    this.commands = commands;
    this.queries = queries;
    this.meters = meters;
  }

  @PostMapping
  ResponseEntity<PaymentResponse> create(
      @AuthenticationPrincipal MerchantProfile merchant,
      @RequestHeader(IDEMPOTENCY_KEY) @Pattern(regexp = KEY_PATTERN) String idempotencyKey,
      @Valid @RequestBody CreatePaymentRequest request) {
    var command =
        new CreatePayment(
            idempotencyKey,
            request.merchantReference(),
            new Money(request.amount(), request.currency()),
            request.paymentMethodToken(),
            request.captureMode(),
            request.description());
    return respond("create", commands.create(merchant, command));
  }

  @PostMapping("/{paymentId}/cancel")
  ResponseEntity<PaymentResponse> cancel(
      @AuthenticationPrincipal MerchantProfile merchant,
      @RequestHeader(IDEMPOTENCY_KEY) @Pattern(regexp = KEY_PATTERN) String idempotencyKey,
      @PathVariable String paymentId) {
    return respond("cancel", commands.cancel(merchant.id(), id(paymentId), idempotencyKey));
  }

  @GetMapping("/{paymentId}")
  PaymentResponse get(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String paymentId) {
    return PaymentResponse.from(queries.get(merchant.id(), id(paymentId)));
  }

  @GetMapping("/{paymentId}/transitions")
  TransitionList transitions(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String paymentId) {
    return new TransitionList(
        queries.history(merchant.id(), id(paymentId)).stream()
            .map(TransitionResponse::from)
            .toList());
  }

  @GetMapping
  PaymentPage list(
      @AuthenticationPrincipal MerchantProfile merchant,
      @RequestParam(required = false) @Pattern(regexp = PaymentDtos.REFERENCE_PATTERN)
          String merchantReference,
      @RequestParam(required = false) PaymentStatus status,
      @RequestParam(required = false) Instant createdFrom,
      @RequestParam(required = false) Instant createdTo,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
    var filter =
        new Filter(
            merchantReference,
            status,
            createdFrom,
            createdTo,
            cursor == null ? null : CursorCodec.decode(cursor));
    var page = queries.search(merchant.id(), filter, limit);
    return new PaymentPage(
        page.items().stream().map(PaymentResponse::from).toList(),
        page.next() == null ? null : CursorCodec.encode(page.next()));
  }

  private ResponseEntity<PaymentResponse> respond(
      String operation, CommandResult<PaymentView> result) {
    meters
        .counter(
            "payments.commands",
            "operation",
            operation,
            "replayed",
            Boolean.toString(result.replayed()))
        .increment();
    return ResponseEntity.status(result.responseStatus())
        .header(REPLAYED, Boolean.toString(result.replayed()))
        .body(PaymentResponse.from(result.body()));
  }

  static UUID id(String paymentId) {
    return PublicId.PAYMENT.decode(paymentId).orElseThrow(PaymentQueryService::paymentNotFound);
  }
}
