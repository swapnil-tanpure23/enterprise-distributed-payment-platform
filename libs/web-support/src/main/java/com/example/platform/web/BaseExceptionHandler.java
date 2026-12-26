package com.example.platform.web;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Common error mapping. Each service extends this and adds its own domain errors. */
public abstract class BaseExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(BaseExceptionHandler.class);

  /** One invalid input. */
  public record FieldError(String field, String message) {}

  private final MeterRegistry meters;

  protected BaseExceptionHandler(MeterRegistry meters) {
    this.meters = meters;
  }

  protected ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
    count(code);
    return ResponseEntity.status(status).body(ApiProblem.of(status, code, detail));
  }

  @ExceptionHandler(ConstraintViolationException.class)
  ResponseEntity<ProblemDetail> onConstraintViolation(ConstraintViolationException e) {
    return ResponseEntity.badRequest()
        .body(
            invalid(
                e.getConstraintViolations().stream()
                    .map(v -> new FieldError(v.getPropertyPath().toString(), v.getMessage()))
                    .toList()));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> onUnexpected(Exception e) throws Exception {
    if (e instanceof AccessDeniedException || e instanceof AuthenticationException) {
      throw e; // Spring Security's filters answer these.
    }
    LOG.error("Unhandled exception", e);
    return problem(
        HttpStatus.INTERNAL_SERVER_ERROR,
        ApiProblem.INTERNAL_ERROR,
        "An unexpected error occurred. Quote the correlation ID when reporting it.");
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<FieldError> errors =
        e.getBindingResult().getFieldErrors().stream()
            .map(f -> new FieldError(f.getField(), f.getDefaultMessage()))
            .toList();
    return ResponseEntity.badRequest().body(invalid(errors));
  }

  @Override
  protected ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<FieldError> errors =
        e.getParameterValidationResults().stream()
            .flatMap(
                r ->
                    r.getResolvableErrors().stream()
                        .map(error -> new FieldError(fieldName(r, error), message(error))))
            .toList();
    return ResponseEntity.badRequest().body(invalid(errors));
  }

  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    // The parser message can echo request content, so it is not returned.
    count(ApiProblem.MALFORMED_REQUEST);
    return ResponseEntity.badRequest()
        .body(
            ApiProblem.of(
                HttpStatus.BAD_REQUEST,
                ApiProblem.MALFORMED_REQUEST,
                "The request body is not valid JSON for this operation."));
  }

  @Override
  protected ResponseEntity<Object> createResponseEntity(
      Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    if (body instanceof ProblemDetail problem
        && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
      HttpStatus known = HttpStatus.resolve(status.value());
      String code =
          status.value() == 400 || known == null ? ApiProblem.MALFORMED_REQUEST : known.name();
      count(code);
      ApiProblem.describe(problem, code);
    }
    return super.createResponseEntity(body, headers, status, request);
  }

  private ProblemDetail invalid(List<FieldError> errors) {
    count(ApiProblem.VALIDATION_FAILED);
    ProblemDetail problem =
        ApiProblem.of(
            HttpStatus.BAD_REQUEST,
            ApiProblem.VALIDATION_FAILED,
            "One or more fields are invalid.");
    problem.setProperty("errors", errors);
    return problem;
  }

  private void count(String code) {
    meters.counter("api.errors", "code", code).increment();
  }

  private static String fieldName(
      org.springframework.validation.method.ParameterValidationResult result,
      MessageSourceResolvable error) {
    return error instanceof org.springframework.validation.FieldError field
        ? field.getField()
        : result.getMethodParameter().getParameterName();
  }

  private static String message(MessageSourceResolvable error) {
    return error.getDefaultMessage() == null ? "is invalid" : error.getDefaultMessage();
  }
}
