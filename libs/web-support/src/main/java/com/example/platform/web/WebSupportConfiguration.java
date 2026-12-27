package com.example.platform.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/** Import this from a service to get the shared HTTP behaviour. */
@Configuration(proxyBeanMethods = false)
public class WebSupportConfiguration {

  @Bean
  static RequiredConfiguration requiredConfiguration(ConfigurableEnvironment environment) {
    return new RequiredConfiguration(environment);
  }

  @Bean
  ProblemWriter problemWriter(ObjectMapper objectMapper) {
    return new ProblemWriter(objectMapper);
  }

  @Bean
  FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter() {
    var registration = new FilterRegistrationBean<>(new CorrelationIdFilter());
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }

  @Bean
  FilterRegistrationBean<RequestSizeLimitFilter> requestSizeLimitFilter(
      @Value("${app.http.max-request-bytes:16384}") int maxBytes, ProblemWriter problems) {
    var registration = new FilterRegistrationBean<>(new RequestSizeLimitFilter(maxBytes, problems));
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
    return registration;
  }
}
