package com.example.ledger.adapter.inbound.rest;

import com.example.ledger.domain.exception.LedgerException;
import com.example.platform.web.ApiProblem;
import com.example.platform.web.BaseExceptionHandler;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class LedgerExceptionHandler extends BaseExceptionHandler {

  LedgerExceptionHandler(MeterRegistry meters) {
    super(meters);
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onLedgerException(LedgerException e) {
    HttpStatus status =
        switch (e.reason()) {
          case JOURNAL_UNBALANCED, INVALID_JOURNAL, ACCOUNT_NOT_FOUND ->
              HttpStatus.UNPROCESSABLE_ENTITY;
          case OPERATION_CONFLICT -> HttpStatus.CONFLICT;
        };
    return problem(status, e.reason().name(), e.getMessage());
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onInvalidId(LedgerController.InvalidIdException e) {
    return problem(
        HttpStatus.BAD_REQUEST,
        ApiProblem.VALIDATION_FAILED,
        "A payment or merchant ID is malformed.");
  }
}
