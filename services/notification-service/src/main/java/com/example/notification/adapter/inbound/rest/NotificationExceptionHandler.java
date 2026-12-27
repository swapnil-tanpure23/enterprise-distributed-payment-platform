package com.example.notification.adapter.inbound.rest;

import com.example.notification.domain.exception.NotificationException;
import com.example.platform.web.BaseExceptionHandler;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class NotificationExceptionHandler extends BaseExceptionHandler {

  NotificationExceptionHandler(MeterRegistry meters) {
    super(meters);
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> onNotificationException(NotificationException e) {
    HttpStatus status =
        switch (e.reason()) {
          case ENDPOINT_NOT_FOUND, DELIVERY_NOT_FOUND -> HttpStatus.NOT_FOUND;
          case DUPLICATE_ENDPOINT, TOO_MANY_ENDPOINTS, ENDPOINT_NOT_ACTIVE, DELIVERY_PENDING ->
              HttpStatus.CONFLICT;
          case URL_NOT_ALLOWED, VERIFICATION_FAILED -> HttpStatus.UNPROCESSABLE_ENTITY;
          case VERIFICATION_TOO_SOON -> HttpStatus.TOO_MANY_REQUESTS;
        };
    return problem(status, e.reason().name(), e.getMessage());
  }
}
