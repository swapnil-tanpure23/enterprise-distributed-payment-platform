package com.example.payment.adapter.outbound.persistence;

import com.example.payment.domain.model.Money;
import com.example.payment.domain.port.DailyUsage;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDailyUsage implements DailyUsage {

  private final JdbcClient jdbc;

  JdbcDailyUsage(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public boolean tryReserve(UUID merchantId, LocalDate day, Money money, long limitMinor) {
    if (money.amountMinor() > limitMinor) {
      return false; // The day's first insert below has no existing row to check against.
    }
    // Written as a subtraction so that the comparison cannot overflow.
    return jdbc.sql(
                """
                INSERT INTO merchant_daily_usage AS u (merchant_id, usage_date, currency,
                                                       amount_minor)
                VALUES (:merchantId, :day, :currency, :amount)
                ON CONFLICT (merchant_id, usage_date, currency)
                DO UPDATE SET amount_minor = u.amount_minor + excluded.amount_minor
                WHERE u.amount_minor <= :limit - excluded.amount_minor
                """)
            .param("merchantId", merchantId)
            .param("day", day)
            .param("currency", money.currency().name())
            .param("amount", money.amountMinor())
            .param("limit", limitMinor)
            .update()
        == 1;
  }

  @Override
  public void release(UUID merchantId, LocalDate day, Money money) {
    jdbc.sql(
            """
            UPDATE merchant_daily_usage SET amount_minor = amount_minor - :amount
            WHERE merchant_id = :merchantId AND usage_date = :day AND currency = :currency
            """)
        .param("amount", money.amountMinor())
        .param("merchantId", merchantId)
        .param("day", day)
        .param("currency", money.currency().name())
        .update();
  }
}
