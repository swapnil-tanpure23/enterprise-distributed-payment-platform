package com.example.risk.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.risk.domain.model.AcceptedPayment;
import com.example.risk.domain.port.VelocityBuckets;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcVelocityBuckets implements VelocityBuckets {

  private final JdbcClient jdbc;

  JdbcVelocityBuckets(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void add(AcceptedPayment payment) {
    jdbc.sql(
            """
            INSERT INTO merchant_velocity_buckets AS b (merchant_id, bucket_start, currency,
                                                        payment_count, amount_minor)
            VALUES (:merchantId, :bucketStart, :currency, 1, :amount)
            ON CONFLICT (merchant_id, bucket_start, currency)
            DO UPDATE SET payment_count = b.payment_count + 1,
                          amount_minor = b.amount_minor + excluded.amount_minor
            """)
        .param("merchantId", payment.merchantId())
        .param("bucketStart", payment.bucketStart().atOffset(UTC))
        .param("currency", payment.currency())
        .param("amount", payment.amountMinor())
        .update();
  }
}
