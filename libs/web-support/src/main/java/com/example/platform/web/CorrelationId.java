package com.example.platform.web;

import org.slf4j.MDC;

/** Access to the correlation ID of the request being handled on this thread. */
public final class CorrelationId {

  public static final String HEADER = "X-Correlation-Id";
  static final String MDC_KEY = "correlationId";

  private CorrelationId() {}

  /** The current correlation ID, or null outside a request. */
  public static String current() {
    return MDC.get(MDC_KEY);
  }
}
