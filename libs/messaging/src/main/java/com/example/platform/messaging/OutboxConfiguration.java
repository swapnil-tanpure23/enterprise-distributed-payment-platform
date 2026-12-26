package com.example.platform.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Import this into a service that publishes events. Its database needs {@code outbox_events}. */
@Configuration(proxyBeanMethods = false)
@Import(MessagingConfiguration.class)
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxConfiguration {

  @Bean
  Outbox outbox(
      JdbcClient jdbc,
      EventCodec codec,
      Tracer tracer,
      @Value("${spring.application.name}") String producer) {
    return new Outbox(jdbc, codec, tracer, producer);
  }

  @Bean
  OutboxStore outboxStore(JdbcClient jdbc) {
    return new OutboxStore(jdbc);
  }

  @Bean
  OutboxRelay outboxRelay(
      OutboxStore store,
      KafkaTemplate<String, String> kafka,
      Propagator propagator,
      OutboxProperties properties,
      MeterRegistry meters) {
    return new OutboxRelay(store, kafka, propagator, properties, meters);
  }

  @Bean
  MeterBinder outboxBacklog(OutboxStore store) {
    return registry -> {
      Gauge.builder("outbox.unpublished", store, s -> s.backlog().count()).register(registry);
      Gauge.builder("outbox.oldest.age", store, s -> s.backlog().oldestAgeSeconds())
          .baseUnit("seconds")
          .register(registry);
    };
  }
}
