package com.example.notification.config;

import com.example.platform.merchant.MerchantApiSecurity;
import com.example.platform.merchant.MerchantDirectory;
import com.example.platform.web.ProblemWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

  @Bean
  SecurityFilterChain api(HttpSecurity http, MerchantDirectory merchants, ProblemWriter problems)
      throws Exception {
    return MerchantApiSecurity.protect(
        http, merchants, problems, "/api/v1/webhook-endpoints/**", "/api/v1/webhook-deliveries/**");
  }
}
