package com.example.payment.adapter.inbound.rest;

import com.example.payment.domain.exception.PaymentException;
import com.example.platform.web.ApiProblem;
import com.example.platform.web.BaseExceptionHandler;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class PaymentExceptionHandler extends BaseExceptionHandler {

  PaymentExceptionHandler(MeterRegistry meters) {
    super(meters);
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onPaymentException(PaymentException e) {
    HttpStatus status =
        switch (e.reason()) {
          case PAYMENT_NOT_FOUND, REFUND_NOT_FOUND -> HttpStatus.NOT_FOUND;
          case INVALID_STATE_TRANSITION,
              IDEMPOTENCY_KEY_REUSED,
              DUPLICATE_MERCHANT_REFERENCE,
              CONCURRENT_MODIFICATION ->
              HttpStatus.CONFLICT;
          case MERCHANT_SUSPENDED -> HttpStatus.FORBIDDEN;
          case CURRENCY_NOT_SUPPORTED,
              TRANSACTION_LIMIT_EXCEEDED,
              DAILY_LIMIT_EXCEEDED,
              AMOUNT_EXCEEDS_REFUNDABLE ->
              HttpStatus.UNPROCESSABLE_ENTITY;
        };
    return problem(status, e.reason().name(), e.getMessage());
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onInvalidCursor(CursorCodec.InvalidCursorException e) {
    return problem(
        HttpStatus.BAD_REQUEST,
        ApiProblem.VALIDATION_FAILED,
        "The cursor is not one this API returned.");
  }
}
