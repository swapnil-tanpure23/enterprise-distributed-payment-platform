package com.example.payment.adapter.inbound.rest;

import com.example.payment.application.PaymentView;
import com.example.payment.domain.model.CaptureMode;
import com.example.payment.domain.model.PaymentStatus;
import com.example.payment.domain.model.StateTransition;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.PublicId;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** Request and response bodies, kept separate from the domain so either can change alone. */
final class PaymentDtos {

  static final String REFERENCE_PATTERN = "[A-Za-z0-9._-]{1,120}";
  static final long MAX_AMOUNT = 1_000_000_000_000L;

  private PaymentDtos() {}

  record CreatePaymentRequest(
      @NotBlank @Pattern(regexp = REFERENCE_PATTERN) String merchantReference,
      @NotNull @Positive @Max(MAX_AMOUNT) Long amount,
      @NotNull CurrencyCode currency,
      // Accepts simulator tokens only, so a real card number cannot be submitted here.
      @NotNull
          @Pattern(
              regexp = "tok_test_[a-z_]{1,100}",
              message = "must be a simulator token such as tok_test_visa_approved")
          String paymentMethodToken,
      @NotNull CaptureMode captureMode,
      @Size(max = 240) String description) {

    @Override
    public String toString() {
      return "CreatePaymentRequest[" + merchantReference + "]";
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record PaymentResponse(
      String paymentId,
      String merchantReference,
      PaymentStatus status,
      String failureCode,
      long amount,
      CurrencyCode currency,
      CaptureMode captureMode,
      String description,
      Instant createdAt,
      Instant updatedAt,
      String statusUrl) {

    static PaymentResponse from(PaymentView p) {
      String id = PublicId.PAYMENT.encode(p.id());
      return new PaymentResponse(
          id,
          p.merchantReference(),
          p.status(),
          p.failureCode(),
          p.amount(),
          p.currency(),
          p.captureMode(),
          p.description(),
          p.createdAt(),
          p.updatedAt(),
          "/api/v1/payments/" + id);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record PaymentPage(List<PaymentResponse> items, String nextCursor) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record TransitionResponse(
      PaymentStatus from, PaymentStatus to, String reasonCode, Instant occurredAt) {

    static TransitionResponse from(StateTransition t) {
      return new TransitionResponse(t.from(), t.to(), t.reasonCode(), t.occurredAt());
    }
  }

  record TransitionList(List<TransitionResponse> items) {}
}
