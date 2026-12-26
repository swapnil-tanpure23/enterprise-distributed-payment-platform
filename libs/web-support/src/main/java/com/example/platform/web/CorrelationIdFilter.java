package com.example.platform.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Accepts the caller's correlation ID when it is well formed, otherwise creates one. The strict
 * pattern keeps caller-controlled text from forging log lines.
 */
class CorrelationIdFilter extends OncePerRequestFilter {

  private static final Pattern ACCEPTED = Pattern.compile("[A-Za-z0-9._-]{1,100}");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String supplied = request.getHeader(CorrelationId.HEADER);
    String id =
        supplied != null && ACCEPTED.matcher(supplied).matches()
            ? supplied
            : UUID.randomUUID().toString();
    MDC.put(CorrelationId.MDC_KEY, id);
    response.setHeader(CorrelationId.HEADER, id);
    try {
      chain.doFilter(request, response);
    } finally {
      MDC.remove(CorrelationId.MDC_KEY);
    }
  }
}
