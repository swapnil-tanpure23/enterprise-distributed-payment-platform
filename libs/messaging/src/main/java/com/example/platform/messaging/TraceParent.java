package com.example.platform.messaging;

import io.micrometer.tracing.Span;

/** W3C {@code traceparent} text for a span. */
final class TraceParent {

  static final String HEADER = "traceparent";

  private TraceParent() {}

  /** Returns null when there is no usable span. */
  static String of(Span span) {
    if (span == null || span.isNoop() && span.context().traceId().isEmpty()) {
      return null;
    }
    var context = span.context();
    String flags = Boolean.TRUE.equals(context.sampled()) ? "01" : "00";
    return "00-" + context.traceId() + "-" + context.spanId() + "-" + flags;
  }
}
