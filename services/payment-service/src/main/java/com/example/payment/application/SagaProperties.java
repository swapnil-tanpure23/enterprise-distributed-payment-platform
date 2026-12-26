package com.example.payment.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param pollInterval pause between looks for overdue answers
 * @param responseTimeout how long to wait for an answer before asking again; doubles each time
 * @param maxResponseTimeout where the doubling stops
 */
@Validated
@ConfigurationProperties("app.saga")
public record SagaProperties(
    @NotNull Duration pollInterval,
    @NotNull Duration responseTimeout,
    @NotNull Duration maxResponseTimeout) {

  /** The wait after the given number of requests. */
  Duration waitAfter(int requestsSent) {
    Duration doubled = responseTimeout.multipliedBy(1L << Math.min(requestsSent - 1, 20));
    return doubled.compareTo(maxResponseTimeout) < 0 ? doubled : maxResponseTimeout;
  }
}
