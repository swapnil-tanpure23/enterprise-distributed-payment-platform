package com.example.payment.adapter.outbound.persistence;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Payments that are not getting anywhere on their own. */
@Component
class SagaMetrics implements MeterBinder {

  private final JdbcClient jdbc;

  SagaMetrics(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void bindTo(MeterRegistry registry) {
    gauge(registry, "saga.stuck", "next_request_at IS NOT NULL AND requests_sent > 3");
    gauge(registry, "saga.awaiting.review", "current_step = 'RISK_REVIEW'");
    gauge(registry, "saga.awaiting.resolution", "current_step = 'MANUAL_RESOLUTION'");
  }

  private void gauge(MeterRegistry registry, String name, String condition) {
    Gauge.builder(name, () -> count(condition)).register(registry);
  }

  private long count(String condition) {
    return jdbc.sql("SELECT count(*) FROM payment_sagas WHERE " + condition)
        .query(Long.class)
        .single();
  }
}
