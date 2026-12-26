package com.example.processor.adapter.outbound.provider;

import com.example.processor.config.ProviderProperties;
import com.example.processor.domain.model.Charge;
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
  public Result submit(Charge charge) {
    var request =
        http.post()
            .uri("/v1/charges")
            .header("Idempotency-Key", charge.idempotencyKey())
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                Map.of(
                    "amountMinor", charge.amountMinor(),
                    "currency", charge.currency(),
                    "paymentMethodToken", charge.paymentMethodToken()));
    return count(
        "submit",
        call(
            request,
            status ->
                switch (status) {
                  case 503 -> new NotExecuted("TRY_AGAIN");
                  case 400 -> new Executed(false, null, "INVALID_REQUEST");
                  default -> new Ambiguous("HTTP " + status);
                }));
  }

  @Override
  public Result lookUp(Charge charge) {
    var request = http.get().uri("/v1/charges/{key}", charge.idempotencyKey());
    Result result =
        call(request, status -> status == 404 ? new NotFound() : new Ambiguous("HTTP " + status));
    // An unreachable provider says nothing about the charge being looked up.
    return count("lookup", result instanceof NotExecuted n ? new Ambiguous(n.code()) : result);
  }

  private interface ErrorMeaning {
    Result of(int status);
  }

  private static Result call(RestClient.RequestHeadersSpec<?> request, ErrorMeaning errors) {
    try {
      return request.exchange(
          (sent, response) -> {
            int status = response.getStatusCode().value();
            return status == 200 ? verdict(response.bodyTo(JsonNode.class)) : errors.of(status);
          });
    } catch (RestClientException e) {
      return neverSent(e)
          ? new NotExecuted("UNREACHABLE")
          : new Ambiguous(e.getClass().getSimpleName());
    }
  }

  private static Result verdict(JsonNode body) {
    String status = body == null ? "" : body.path("status").asText();
    String reference = body == null ? "" : body.path("reference").asText();
    if (!status.equals("CAPTURED") && !status.equals("DECLINED")
        || reference.isEmpty()
        || reference.length() > 160) {
      return new Ambiguous("Unusable answer");
    }
    String code = body.path("code").asText();
    return new Executed(
        status.equals("CAPTURED"),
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
