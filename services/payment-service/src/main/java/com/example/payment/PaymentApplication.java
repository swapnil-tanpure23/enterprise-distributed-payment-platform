package com.example.payment;

import com.example.platform.merchant.MerchantAuthConfiguration;
import com.example.platform.messaging.ConsumerConfiguration;
import com.example.platform.messaging.OutboxConfiguration;
import com.example.platform.web.WebSupportConfiguration;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Callers authenticate with merchant API keys, so the default in-memory user is switched off. */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
@Import({
  WebSupportConfiguration.class,
  MerchantAuthConfiguration.class,
  OutboxConfiguration.class,
  ConsumerConfiguration.class
})
public class PaymentApplication {

  public static void main(String[] args) {
    SpringApplication.run(PaymentApplication.class, args);
  }

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
