package com.example.notification;

import com.example.platform.merchant.MerchantAuthConfiguration;
import com.example.platform.messaging.ConsumerConfiguration;
import com.example.platform.web.WebSupportConfiguration;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@Import({
  WebSupportConfiguration.class,
  MerchantAuthConfiguration.class,
  ConsumerConfiguration.class
})
public class NotificationApplication {

  public static void main(String[] args) {
    SpringApplication.run(NotificationApplication.class, args);
  }

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
