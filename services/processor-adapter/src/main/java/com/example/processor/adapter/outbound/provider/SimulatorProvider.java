package com.example.processor.adapter.outbound.provider;

import com.example.processor.config.ProviderProperties;
import com.example.processor.domain.model.Operation;
import com.example.processor.domain.port.PaymentProvider;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Speaks to the provider simulator. What its answers guarantee is documented in its README.
 * Whatever is not clearly documented as "not executed" counts as ambiguous.
 */
@Component
class SimulatorProvider implements PaymentProvider {

  private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,79}");

  private final RestClient http;
  private final MeterRegistry meters;

  SimulatorProvider(
      RestClient.Builder builder, ProviderProperties properties, MeterRegistry meters) {
    var requests =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build());
    requests.setReadTimeout(properties.readTimeout());
    this.http = builder.requestFactory(requests).baseUrl(properties.baseUrl()).build();
    this.meters = meters;
  }

  @Override
  public String name() {
    return "simulator";
  }

  @Override
  public Result submit(Operation operation) {
    var request =
        http.post()
            .uri(path(operation))
            .header("Idempotency-Key", operation.idempotencyKey())
            .contentType(MediaType.APPLICATION_JSON)
            .body(body(operation));
    return count(
        "submit",
        call(
            operation,
            request,
            status ->
                switch (status) {
                  case 503 -> new NotExecuted("TRY_AGAIN");
                  case 400 -> new Executed(false, null, "INVALID_REQUEST");
                  default -> new Ambiguous("HTTP " + status);
                }));
  }

  @Override
  public Result lookUp(Operation operation) {
    var request = http.get().uri(path(operation) + "/{key}", operation.idempotencyKey());
    Result result =
        call(
            operation,
            request,
            status -> status == 404 ? new NotFound() : new Ambiguous("HTTP " + status));
    // An unreachable provider says nothing about the operation being looked up.
    return count("lookup", result instanceof NotExecuted n ? new Ambiguous(n.code()) : result);
  }

  private static String path(Operation operation) {
    return switch (operation.operationType()) {
      case CHARGE -> "/v1/charges";
      case REFUND -> "/v1/refunds";
    };
  }

  private static Map<String, Object> body(Operation operation) {
    return switch (operation.operationType()) {
      case CHARGE ->
          Map.of(
              "amountMinor", operation.amountMinor(),
              "currency", operation.currency(),
              "paymentMethodToken", operation.paymentMethodToken());
      case REFUND ->
          Map.of(
              "amountMinor", operation.amountMinor(),
              "currency", operation.currency(),
              "chargeReference", operation.chargeReference());
    };
  }

  private interface ErrorMeaning {
    Result of(int status);
  }

  private static Result call(
      Operation operation, RestClient.RequestHeadersSpec<?> request, ErrorMeaning errors) {
    try {
      return request.exchange(
          (sent, response) -> {
            int status = response.getStatusCode().value();
            return status == 200
                ? verdict(operation, response.bodyTo(JsonNode.class))
                : errors.of(status);
          });
    } catch (RestClientException e) {
      return neverSent(e)
          ? new NotExecuted("UNREACHABLE")
          : new Ambiguous(e.getClass().getSimpleName());
    }
  }

  private static Result verdict(Operation operation, JsonNode body) {
    String success =
        switch (operation.operationType()) {
          case CHARGE -> "CAPTURED";
          case REFUND -> "REFUNDED";
        };
    String status = body == null ? "" : body.path("status").asText();
    String reference = body == null ? "" : body.path("reference").asText();
    if (!status.equals(success) && !status.equals("DECLINED")
        || reference.isEmpty()
        || reference.length() > 160) {
      return new Ambiguous("Unusable answer");
    }
    String code = body.path("code").asText();
    return new Executed(
        status.equals(success),
        reference,
        CODE.matcher(code).matches() ? code : "UNRECOGNIZED_CODE");
  }

  private static boolean neverSent(Throwable error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
        return true;
      }
    }
    return false;
  }

  private Result count(String call, Result result) {
    String name = result.getClass().getSimpleName();
    meters.counter("provider.calls", "call", call, "result", name).increment();
    return result;
  }
}
