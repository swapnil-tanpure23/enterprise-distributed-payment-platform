package com.example.platform.merchant;

import com.example.platform.web.ProblemWriter;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/** The security rules of an API for merchants. The principal is a {@link MerchantProfile}. */
public final class MerchantApiSecurity {

  private MerchantApiSecurity() {}

  /** Opens the given paths to authenticated merchants and denies everything else. */
  public static SecurityFilterChain protect(
      HttpSecurity http, MerchantDirectory merchants, ProblemWriter problems, String... paths)
      throws Exception {
    var unauthenticated = problems.unauthenticated(ApiKeyAuthenticationFilter.SCHEME);
    return http.authorizeHttpRequests(
            requests ->
                requests
                    // Actuator listens on the management port, which is never routed publicly.
                    .requestMatchers(EndpointRequest.toAnyEndpoint())
                    .permitAll()
                    .requestMatchers(paths)
                    .authenticated()
                    .anyRequest()
                    .denyAll())
        .addFilterBefore(
            new ApiKeyAuthenticationFilter(merchants, problems),
            UsernamePasswordAuthenticationFilter.class)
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
