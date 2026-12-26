package com.example.platform.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;

/** Import this into a service that consumes events. Its database needs the inbox table. */
@Configuration(proxyBeanMethods = false)
@Import(MessagingConfiguration.class)
@EnableConfigurationProperties(ConsumerRetryProperties.class)
public class ConsumerConfiguration {

  @Bean
  Inbox inbox(JdbcClient jdbc) {
    return new Inbox(jdbc);
  }

  @Bean
  CommonErrorHandler consumerErrorHandler(
      KafkaTemplate<String, String> kafka,
      EventCodec codec,
      ConsumerRetryProperties retry,
      MeterRegistry meters,
      Clock clock) {
    return ConsumerErrorHandling.create(kafka, codec, retry, meters, clock);
  }
}
