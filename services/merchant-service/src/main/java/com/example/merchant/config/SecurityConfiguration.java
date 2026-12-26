package com.example.merchant.config;

import com.example.platform.web.ProblemWriter;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

  private static final String ADMIN = IdentityProperties.Role.PLATFORM_ADMIN.name();
  private static final String OPS = IdentityProperties.Role.OPS_ANALYST.name();
  private static final String SERVICE = IdentityProperties.Role.SERVICE.name();

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  @Bean
  UserDetailsService identities(IdentityProperties properties, PasswordEncoder encoder) {
    return new InMemoryUserDetailsManager(
        properties.identities().stream()
            .map(
                i ->
                    User.withUsername(i.username())
                        .password(encoder.encode(i.password()))
                        .roles(i.role().name())
                        .build())
            .toList());
  }

  @Bean
  SecurityFilterChain api(HttpSecurity http, ProblemWriter problems) throws Exception {
    var unauthenticated = problems.unauthenticated("Basic realm=\"merchant-service\"");
    return http.authorizeHttpRequests(
            requests ->
                requests
                    // Actuator listens on the management port, which is never routed publicly.
                    .requestMatchers(EndpointRequest.toAnyEndpoint())
                    .permitAll()
                    .requestMatchers("/internal/**")
                    .hasRole(SERVICE)
                    .requestMatchers(HttpMethod.GET, "/api/v1/merchants/**")
                    .hasAnyRole(ADMIN, OPS)
                    .requestMatchers("/api/v1/merchants/**")
                    .hasRole(ADMIN)
                    .anyRequest()
                    .denyAll())
        .httpBasic(basic -> basic.authenticationEntryPoint(unauthenticated))
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(unauthenticated)
                    .accessDeniedHandler(problems.accessDenied()))
        // Safe without CSRF tokens: there are no cookies or sessions to ride on.
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .build();
  }
}
