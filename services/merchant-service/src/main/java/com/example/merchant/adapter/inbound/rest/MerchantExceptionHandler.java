package com.example.merchant.adapter.inbound.rest;

import com.example.merchant.domain.exception.MerchantException;
import com.example.platform.web.BaseExceptionHandler;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class MerchantExceptionHandler extends BaseExceptionHandler {

  MerchantExceptionHandler(MeterRegistry meters) {
    super(meters);
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onMerchantException(MerchantException e) {
    HttpStatus status =
        switch (e.reason()) {
          case MERCHANT_NOT_FOUND, CREDENTIAL_NOT_FOUND -> HttpStatus.NOT_FOUND;
          case CREDENTIAL_NOT_ACTIVE, DUPLICATE_EXTERNAL_REFERENCE -> HttpStatus.CONFLICT;
          case INVALID_LIMITS -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
    return problem(status, e.reason().name(), e.getMessage());
  }
}
