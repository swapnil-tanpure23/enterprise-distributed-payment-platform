package com.example.risk.adapter.outbound.persistence;

import static java.time.ZoneOffset.UTC;

import com.example.risk.domain.model.PaymentToAssess;
import com.example.risk.domain.model.RiskLevel;
import com.example.risk.domain.policy.RiskSignals;
import com.example.risk.domain.port.PaymentHistory;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Uses the payment's own time throughout, so that late and repeated events change nothing. */
@Repository
class JdbcPaymentHistory implements PaymentHistory {

  private final JdbcClient jdbc;

  JdbcPaymentHistory(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public RiskSignals count(PaymentToAssess payment) {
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
        .param("bucketStart", payment.requestedAt().truncatedTo(ChronoUnit.MINUTES).atOffset(UTC))
        .param("currency", payment.currency())
        .param("amount", payment.amountMinor())
        .update();
    return new Signals(payment);
  }

  private final class Signals implements RiskSignals {

    private final PaymentToAssess payment;

    Signals(PaymentToAssess payment) {
      this.payment = payment;
    }

    @Override
    public long merchantPayments(Duration window) {
      return jdbc.sql(
              """
              SELECT coalesce(sum(payment_count), 0) FROM merchant_velocity_buckets
              WHERE merchant_id = :merchantId AND bucket_start > :from AND bucket_start <= :to
              """)
          .param("merchantId", payment.merchantId())
          .param("from", payment.requestedAt().minus(window).atOffset(UTC))
          .param("to", payment.requestedAt().atOffset(UTC))
          .query(Long.class)
          .single();
    }

    @Override
    public long sameAttempts(Duration window) {
      return 1
          + jdbc.sql(
                  """
                  SELECT count(*) FROM risk_decisions
                  WHERE merchant_id = :merchantId AND requested_at > :from AND requested_at <= :to
                    AND amount_minor = :amount AND currency = :currency
                    AND payment_method_token_ref = :token
                  """)
              .param("merchantId", payment.merchantId())
              .param("from", payment.requestedAt().minus(window).atOffset(UTC))
              .param("to", payment.requestedAt().atOffset(UTC))
              .param("amount", payment.amountMinor())
              .param("currency", payment.currency())
              .param("token", payment.paymentMethodToken())
              .query(Long.class)
              .single();
    }

    @Override
    public RiskLevel merchantLevel() {
      return jdbc.sql(
              """
              SELECT level FROM merchant_risk_levels WHERE merchant_id = :merchantId
              ORDER BY sequence DESC LIMIT 1
              """)
          .param("merchantId", payment.merchantId())
          .query(String.class)
          .optional()
          .map(RiskLevel::valueOf)
          .orElse(RiskLevel.NORMAL);
    }
  }
}
