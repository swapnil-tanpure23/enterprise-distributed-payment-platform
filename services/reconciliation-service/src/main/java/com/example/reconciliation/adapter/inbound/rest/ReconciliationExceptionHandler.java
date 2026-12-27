package com.example.reconciliation.adapter.inbound.rest;

import com.example.platform.web.BaseExceptionHandler;
import com.example.reconciliation.domain.exception.ReconciliationException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ReconciliationExceptionHandler extends BaseExceptionHandler {

  ReconciliationExceptionHandler(MeterRegistry meters) {
    super(meters);
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onReconciliationException(ReconciliationException e) {
    HttpStatus status =
        switch (e.reason()) {
          case FILE_NOT_FOUND, EXCEPTION_NOT_FOUND -> HttpStatus.NOT_FOUND;
          case ALREADY_CLOSED, NOTHING_TO_RESOLVE, UNEXPLAINED_ROWS, MUST_BE_RESOLVED ->
              HttpStatus.CONFLICT;
        };
    return problem(status, e.reason().name(), e.getMessage());
  }
}
