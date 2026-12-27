package com.example.reconciliation;

import com.example.platform.messaging.ConsumerConfiguration;
import com.example.platform.messaging.OutboxConfiguration;
import com.example.platform.web.WebSupportConfiguration;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@ConfigurationPropertiesScan
@Import({WebSupportConfiguration.class, OutboxConfiguration.class, ConsumerConfiguration.class})
public class ReconciliationApplication {

  public static void main(String[] args) {
    SpringApplication.run(ReconciliationApplication.class, args);
  }

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
