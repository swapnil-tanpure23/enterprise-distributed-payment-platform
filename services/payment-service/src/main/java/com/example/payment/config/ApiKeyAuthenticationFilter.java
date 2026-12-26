package com.example.payment.config;

import com.example.payment.application.MerchantDirectory;
import com.example.payment.application.MerchantProfile;
import com.example.platform.web.ApiProblem;
import com.example.platform.web.ProblemWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates {@code Authorization: ApiKey <prefix>.<secret>}. Requests without a valid key carry
 * on unauthenticated and are rejected by the authorization rules.
 */
class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

  static final String SCHEME = "ApiKey";

  private static final Logger LOG = LoggerFactory.getLogger(ApiKeyAuthenticationFilter.class);

  /** Checking the shape first keeps obvious junk away from Merchant Service. */
  private static final Pattern HEADER =
      Pattern.compile(SCHEME + " (ppk_[0-9a-f]{12}\\.[A-Za-z0-9_-]{43})", Pattern.CASE_INSENSITIVE);

  private final MerchantDirectory merchants;
  private final ProblemWriter problems;

  ApiKeyAuthenticationFilter(MerchantDirectory merchants, ProblemWriter problems) {
    this.merchants = merchants;
    this.problems = problems;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    var match = HEADER.matcher(header == null ? "" : header);
    if (match.matches()) {
      Optional<MerchantProfile> merchant;
      try {
        merchant = merchants.authenticate(match.group(1));
      } catch (MerchantDirectory.UnavailableException e) {
        // No stack trace: during an outage this is logged for every request.
        LOG.warn("Cannot authenticate request: {}: {}", e.getMessage(), e.getCause().toString());
        problems.write(
            response,
            HttpStatus.SERVICE_UNAVAILABLE,
            ApiProblem.DEPENDENCY_UNAVAILABLE,
            "Authentication is temporarily unavailable. Retry with the same idempotency key.");
        return;
      }
      merchant.ifPresent(
          m -> {
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(m, null, List.of()));
            SecurityContextHolder.setContext(context);
          });
    }
    chain.doFilter(request, response);
  }
}
