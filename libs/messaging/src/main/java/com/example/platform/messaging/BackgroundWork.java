package com.example.platform.messaging;

import com.example.platform.kernel.CorrelationId;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.Map;

/** Runs stored work later as part of the trace and correlation ID of the event that caused it. */
public class BackgroundWork {

  private final Tracer tracer;
  private final Propagator propagator;

  public BackgroundWork(Tracer tracer, Propagator propagator) {
    this.tracer = tracer;
    this.propagator = propagator;
  }

  /** The current trace, to be stored with the work. Null when there is none. */
  public String currentTrace() {
    return TraceParent.of(tracer.currentSpan());
  }

  @SuppressWarnings("try") // The scope is only opened and closed.
  public void run(String name, String correlationId, String traceparent, Runnable work) {
    Span span =
        propagator
            .extract(
                traceparent == null
                    ? Map.<String, String>of()
                    : Map.of(TraceParent.HEADER, traceparent),
                Map::get)
            .name(name)
            .start();
    try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
      CorrelationId.runWith(correlationId, work::run);
    } catch (RuntimeException e) {
      span.error(e);
      throw e;
    } finally {
      span.end();
    }
  }
}
