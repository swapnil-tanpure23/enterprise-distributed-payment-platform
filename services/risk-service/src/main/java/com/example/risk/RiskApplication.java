package com.example.risk;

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
public class RiskApplication {

  public static void main(String[] args) {
    SpringApplication.run(RiskApplication.class, args);
  }

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
