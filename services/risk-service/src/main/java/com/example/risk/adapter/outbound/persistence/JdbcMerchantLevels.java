package com.example.risk.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.risk.domain.model.RiskLevel;
import com.example.risk.domain.port.MerchantLevels;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcMerchantLevels implements MerchantLevels {

  private final JdbcClient jdbc;

  JdbcMerchantLevels(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void set(UUID merchantId, RiskLevel level, String note, String analyst, Instant now) {
    jdbc.sql(
            """
            INSERT INTO merchant_risk_levels (merchant_id, level, note, set_by, set_at)
            VALUES (:merchantId, :level, :note, :analyst, :now)
            """)
        .param("merchantId", merchantId)
        .param("level", level.name())
        .param("note", note)
        .param("analyst", analyst)
        .param("now", now.atOffset(UTC))
        .update();
  }
}
