package com.example.platform.web;

import com.example.platform.kernel.CorrelationId;
import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/** Builds RFC 9457 bodies carrying a stable machine-readable {@code code}. */
public final class ApiProblem {

  public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
  public static final String MALFORMED_REQUEST = "MALFORMED_REQUEST";
  public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
  public static final String ACCESS_DENIED = "ACCESS_DENIED";
  public static final String DEPENDENCY_UNAVAILABLE = "DEPENDENCY_UNAVAILABLE";
  public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

  private ApiProblem() {}

  public static ProblemDetail of(HttpStatusCode status, String code, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    return describe(problem, code);
  }

  static ProblemDetail describe(ProblemDetail problem, String code) {
    String slug = code.toLowerCase(Locale.ROOT).replace('_', '-');
    problem.setType(URI.create("urn:payment-platform:problem:" + slug));
    problem.setProperty("code", code);
    problem.setProperty("correlationId", CorrelationId.current());
    return problem;
  }
}
