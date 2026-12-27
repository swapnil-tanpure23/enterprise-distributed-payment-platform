package com.example.reconciliation.adapter.outbound.persistence;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** How much work waits for a person, and whether files stay away. */
@Component
class ReconciliationMetrics {

  private final JdbcClient jdbc;

  ReconciliationMetrics(JdbcClient jdbc, MeterRegistry registry) {
    this.jdbc = jdbc;
    String exceptions = "SELECT count(*) FROM reconciliation_exceptions WHERE status = ";
    gauge(registry, "reconciliation.exceptions.open", exceptions + "'OPEN'");
    gauge(registry, "reconciliation.exceptions.resolving", exceptions + "'RESOLVING'");
    gauge(
        registry,
        "reconciliation.awaiting.file.seconds",
        """
        SELECT coalesce(extract(epoch FROM now() - min(completed_at)), 0)
        FROM operations WHERE state = 'AWAITING_FILE'
        """);
  }

  private void gauge(MeterRegistry registry, String name, String sql) {
    Gauge.builder(name, () -> jdbc.sql(sql).query(Double.class).single()).register(registry);
  }
}
