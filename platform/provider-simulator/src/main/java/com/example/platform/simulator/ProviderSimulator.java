package com.example.platform.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

/**
 * An external payment provider, simulated. The README describes its API and test tokens.
 *
 * <p>Executed charges are kept in a file, because a real provider does not forget them when it
 * restarts.
 */
public final class ProviderSimulator implements AutoCloseable {

  /** An executed charge. */
  public record Charge(
      String key,
      long amountMinor,
      String currency,
      String paymentMethodToken,
      String reference,
      String status,
      String code) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String CHARGES = "/v1/charges";

  private final Path journal;
  private final Duration silence;
  private final HttpServer server;
  private final Map<String, Charge> executed = new HashMap<>();
  private final Map<String, Integer> submissions = new HashMap<>();

  /**
   * @param port 0 picks a free one
   * @param silence how long to hold a connection whose answer gets lost
   */
  public ProviderSimulator(int port, Path journal, Duration silence) throws IOException {
    this.journal = journal;
    this.silence = silence;
    if (Files.exists(journal)) {
      for (String line : Files.readAllLines(journal)) {
        Charge charge = JSON.readValue(line, Charge.class);
        executed.put(charge.key(), charge);
      }
    }
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(CHARGES, this::handleCharges);
    server.createContext(
        "/v1/stats", exchange -> answer(exchange, 200, Map.of("executed", executedCount())));
    server.start();
  }

  public static void main(String[] args) throws Exception {
    int port = Integer.parseInt(System.getenv("PROVIDER_SIMULATOR_PORT"));
    Path journal = Path.of(System.getenv("PROVIDER_SIMULATOR_JOURNAL"));
    new ProviderSimulator(port, journal, Duration.ofSeconds(10));
    System.out.println("Provider simulator is ready on port " + port);
    Thread.currentThread().join();
  }

  public String baseUrl() {
    return "http://localhost:" + server.getAddress().getPort();
  }

  /** How often a charge was requested under this key. */
  public synchronized int submissions(String key) {
    return submissions.getOrDefault(key, 0);
  }

  /** The executed charge, or null. */
  public synchronized Charge executed(String key) {
    return executed.get(key);
  }

  public synchronized int executedCount() {
    return executed.size();
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void handleCharges(HttpExchange exchange) throws IOException {
    try {
      String path = exchange.getRequestURI().getPath();
      if (exchange.getRequestMethod().equals("POST") && path.equals(CHARGES)) {
        submit(exchange);
      } else if (exchange.getRequestMethod().equals("GET") && path.startsWith(CHARGES + "/")) {
        lookUp(exchange, path.substring(CHARGES.length() + 1));
      } else {
        answer(exchange, 404, Map.of("code", "NOT_FOUND"));
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      exchange.close();
    }
  }

  private void submit(HttpExchange exchange) throws IOException, InterruptedException {
    String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
    JsonNode body = JSON.readTree(exchange.getRequestBody());
    String token = body.path("paymentMethodToken").asText();
    long amount = body.path("amountMinor").asLong();
    String currency = body.path("currency").asText();
    if (key == null || amount <= 0 || currency.isEmpty() || token.isEmpty()) {
      answer(exchange, 400, Map.of("code", "INVALID_REQUEST"));
      return;
    }
    int attempt = countSubmission(key);
    boolean tryAgain =
        token.equals("tok_test_provider_unavailable")
            || token.equals("tok_test_transient_error") && attempt <= 2;
    if (tryAgain) {
      answer(exchange, 503, Map.of("code", "TRY_AGAIN"));
      return;
    }
    if (token.equals("tok_test_request_lost") && attempt == 1) {
      Thread.sleep(silence);
      return;
    }
    Charge charge = execute(key, amount, currency, token);
    if (charge.amountMinor() != amount
        || !charge.currency().equals(currency)
        || !charge.paymentMethodToken().equals(token)) {
      answer(exchange, 409, Map.of("code", "KEY_REUSED"));
    } else if (List.of("tok_test_response_lost", "tok_test_unresolvable").contains(token)) {
      Thread.sleep(silence);
    } else {
      answer(exchange, 200, view(charge));
    }
  }

  private void lookUp(HttpExchange exchange, String key) throws IOException {
    Charge charge = executed(key);
    if (charge == null) {
      answer(exchange, 404, Map.of("code", "NOT_FOUND"));
    } else if (charge.paymentMethodToken().equals("tok_test_unresolvable")) {
      answer(exchange, 503, Map.of("code", "TRY_AGAIN"));
    } else {
      answer(exchange, 200, view(charge));
    }
  }

  private synchronized int countSubmission(String key) {
    return submissions.merge(key, 1, Integer::sum);
  }

  /** Executes a key once and returns the original charge ever after. */
  private synchronized Charge execute(String key, long amount, String currency, String token)
      throws IOException {
    Charge earlier = executed.get(key);
    if (earlier != null) {
      return earlier;
    }
    String code =
        switch (token) {
          case "tok_test_visa_approved",
              "tok_test_transient_error",
              "tok_test_response_lost",
              "tok_test_request_lost",
              "tok_test_unresolvable" ->
              "APPROVED";
          case "tok_test_visa_declined" -> "INSUFFICIENT_FUNDS";
          default -> "UNKNOWN_TOKEN";
        };
    String status = code.equals("APPROVED") ? "CAPTURED" : "DECLINED";
    var charge = new Charge(key, amount, currency, token, "sim_" + UUID.randomUUID(), status, code);
    Files.writeString(
        journal,
        JSON.writeValueAsString(charge) + "\n",
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND);
    executed.put(key, charge);
    return charge;
  }

  private static Map<String, String> view(Charge charge) {
    return Map.of(
        "reference", charge.reference(), "status", charge.status(), "code", charge.code());
  }

  private static void answer(HttpExchange exchange, int status, Object body) throws IOException {
    byte[] json = JSON.writeValueAsBytes(body);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, json.length);
    exchange.getResponseBody().write(json);
    exchange.close();
  }
}
