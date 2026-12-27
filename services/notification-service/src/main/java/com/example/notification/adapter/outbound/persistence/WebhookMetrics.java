package com.example.notification.adapter.outbound.persistence;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** How far behind deliveries are, and how many need a replay. */
@Component
class WebhookMetrics {

  private final JdbcClient jdbc;

  WebhookMetrics(JdbcClient jdbc, MeterRegistry registry) {
    this.jdbc = jdbc;
    gauge(registry, "webhook.pending", "count(*)", "next_attempt_at IS NOT NULL");
    gauge(registry, "webhook.failed", "count(*)", "status = 'FAILED'");
    // Retries wait on purpose, so only the time after they became due counts.
    gauge(
        registry,
        "webhook.overdue.seconds",
        "coalesce(extract(epoch FROM now() - min(next_attempt_at)), 0)",
        "next_attempt_at <= now()");
  }

  private void gauge(MeterRegistry registry, String name, String value, String condition) {
    String sql = "SELECT " + value + " FROM webhook_deliveries WHERE " + condition;
    Gauge.builder(name, () -> jdbc.sql(sql).query(Double.class).single()).register(registry);
  }
}
