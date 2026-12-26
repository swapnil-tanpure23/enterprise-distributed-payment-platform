package com.example.risk.adapter.inbound.rest;

import com.example.platform.web.BaseExceptionHandler;
import com.example.risk.domain.exception.RiskException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class RiskExceptionHandler extends BaseExceptionHandler {

  RiskExceptionHandler(MeterRegistry meters) {
    super(meters);
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onRiskException(RiskException e) {
    HttpStatus status =
        switch (e.reason()) {
          case REVIEW_NOT_FOUND, MERCHANT_NOT_FOUND -> HttpStatus.NOT_FOUND;
          case REVIEW_ALREADY_DECIDED -> HttpStatus.CONFLICT;
        };
    return problem(status, e.reason().name(), e.getMessage());
  }
}
