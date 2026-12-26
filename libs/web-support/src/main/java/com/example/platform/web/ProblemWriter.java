package com.example.platform.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/** Writes problem details from servlet filters, where exception handlers do not apply. */
public class ProblemWriter {

  private final ObjectMapper objectMapper;

  public ProblemWriter(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  public void write(HttpServletResponse response, HttpStatus status, String code, String detail)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    objectMapper.writeValue(response.getOutputStream(), ApiProblem.of(status, code, detail));
  }

  /** Answers 401 with the given {@code WWW-Authenticate} challenge. */
  public AuthenticationEntryPoint unauthenticated(String challenge) {
    return (request, response, exception) -> {
      response.setHeader("WWW-Authenticate", challenge);
      write(
          response,
          HttpStatus.UNAUTHORIZED,
          ApiProblem.UNAUTHENTICATED,
          "Valid credentials are required.");
    };
  }

  public AccessDeniedHandler accessDenied() {
    return (request, response, exception) ->
        write(
            response,
            HttpStatus.FORBIDDEN,
            ApiProblem.ACCESS_DENIED,
            "These credentials do not permit this operation.");
  }
}
