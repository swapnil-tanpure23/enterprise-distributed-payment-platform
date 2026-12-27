package com.example.payment.adapter.outbound.persistence;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Payments and refunds that are not getting anywhere on their own. */
@Component
class SagaMetrics implements MeterBinder {

  private final JdbcClient jdbc;

  SagaMetrics(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void bindTo(MeterRegistry registry) {
    String overdue = " WHERE next_request_at IS NOT NULL AND requests_sent > 3";
    gauge(registry, "saga.stuck", "payment_sagas" + overdue);
    gauge(registry, "saga.awaiting.review", "payment_sagas WHERE current_step = 'RISK_REVIEW'");
    gauge(
        registry,
        "saga.awaiting.resolution",
        "payment_sagas WHERE current_step = 'MANUAL_RESOLUTION'");
    gauge(registry, "refund.stuck", "refunds" + overdue);
    gauge(
        registry, "refund.awaiting.resolution", "refunds WHERE status = 'FAILED_REQUIRES_REVIEW'");
  }

  private void gauge(MeterRegistry registry, String name, String rows) {
    Gauge.builder(name, () -> count(rows)).register(registry);
  }

  private long count(String rows) {
    return jdbc.sql("SELECT count(*) FROM " + rows).query(Long.class).single();
  }
}
