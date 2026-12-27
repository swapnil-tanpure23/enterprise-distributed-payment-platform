package com.example.platform.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;

/**
 * An external payment provider, simulated. The README describes its API and test tokens.
 *
 * <p>Executed charges and refunds are kept in a file, because a real provider does not forget them
 * when it restarts.
 */
public final class ProviderSimulator implements AutoCloseable {

  /**
   * An executed charge or refund.
   *
   * @param refundOf the reference of the refunded charge; null for a charge
   * @param executedAt null if it was executed before settlement files existed
   */
  public record Execution(
      String key,
      long amountMinor,
      String currency,
      String paymentMethodToken,
      String refundOf,
      String reference,
      String status,
      String code,
      String executedAt) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String CHARGES = "/v1/charges";
  private static final String REFUNDS = "/v1/refunds";
  private static final String REFUND_TOKEN = "tok_test_refund_";
  private static final String APPROVED = "APPROVED";

  private final Path journal;
  private final Duration silence;
  private final HttpServer server;
  private final Map<String, Execution> executed = new HashMap<>();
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
        Execution charge = JSON.readValue(line, Execution.class);
        executed.put(charge.key(), charge);
      }
    }
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(CHARGES, exchange -> handle(exchange, CHARGES));
    server.createContext(REFUNDS, exchange -> handle(exchange, REFUNDS));
    server.createContext("/v1/settlements", this::settlement);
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

  /** How often an operation was requested under this key. */
  public synchronized int submissions(String key) {
    return submissions.getOrDefault(key, 0);
  }

  /** The executed operation, or null. */
  public synchronized Execution executed(String key) {
    return executed.get(key);
  }

  public synchronized int executedCount() {
    return executed.size();
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private void handle(HttpExchange exchange, String resource) throws IOException {
    try {
      String path = exchange.getRequestURI().getPath();
      if (exchange.getRequestMethod().equals("POST") && path.equals(resource)) {
        submit(exchange, resource.equals(REFUNDS));
      } else if (exchange.getRequestMethod().equals("GET") && path.startsWith(resource + "/")) {
        lookUp(exchange, path.substring(resource.length() + 1));
      } else {
        answer(exchange, 404, Map.of("code", "NOT_FOUND"));
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      exchange.close();
    }
  }

  private void settlement(HttpExchange exchange) throws IOException {
    try {
      var period = exchange.getRequestURI().getQuery().split("[=&]");
      byte[] file =
          settlementFile(Instant.parse(period[1]), Instant.parse(period[3]))
              .getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "text/csv");
      exchange.sendResponseHeaders(200, file.length);
      exchange.getResponseBody().write(file);
    } catch (RuntimeException e) {
      answer(exchange, 400, Map.of("code", "INVALID_PERIOD"));
    } finally {
      exchange.close();
    }
  }

  /**
   * Everything that moved money from one time, inclusive, to another, exclusive. Declined
   * operations moved none and are not listed.
   */
  public synchronized String settlementFile(Instant from, Instant to) {
    if (!from.isBefore(to) || to.isAfter(Instant.now())) {
      throw new IllegalArgumentException("Not a period in the past");
    }
    var file = new StringBuilder("settlement,1,simulator," + from + "," + to + "\n");
    file.append("row_reference,provider_reference,operation_id,status,")
        .append("amount_minor,currency,occurred_at\n");
    int rows = 0;
    for (Execution e : executed.values()) {
      if (e.executedAt() == null || e.status().equals("DECLINED")) {
        continue;
      }
      Instant at = Instant.parse(e.executedAt());
      if (!at.isBefore(from) && at.isBefore(to)) {
        String row = "stl_" + e.reference().substring("sim_".length());
        file.append(String.join(",", row, e.reference(), e.key(), e.status()))
            .append("," + e.amountMinor() + "," + e.currency() + "," + at + "\n");
        rows++;
      }
    }
    return file.append("end," + rows + "\n").toString();
  }

  private void submit(HttpExchange exchange, boolean refund)
      throws IOException, InterruptedException {
    String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
    JsonNode body = JSON.readTree(exchange.getRequestBody());
    String subject = body.path(refund ? "chargeReference" : "paymentMethodToken").asText();
    long amount = body.path("amountMinor").asLong();
    String currency = body.path("currency").asText();
    if (key == null || amount <= 0 || currency.isEmpty() || subject.isEmpty()) {
      answer(exchange, 400, Map.of("code", "INVALID_REQUEST"));
      return;
    }
    String token = refund ? tokenOfCharge(subject) : subject;
    String behaviour = behaviour(token, refund);
    int attempt = countSubmission(key);
    boolean tryAgain =
        behaviour.equals("provider_unavailable")
            || behaviour.equals("transient_error") && attempt <= 2;
    if (tryAgain) {
      answer(exchange, 503, Map.of("code", "TRY_AGAIN"));
      return;
    }
    if (behaviour.equals("request_lost") && attempt == 1) {
      Thread.sleep(silence);
      return;
    }
    Execution execution = execute(key, amount, currency, token, refund ? subject : null);
    if (execution.amountMinor() != amount
        || !execution.currency().equals(currency)
        || !subject.equals(refund ? execution.refundOf() : execution.paymentMethodToken())) {
      answer(exchange, 409, Map.of("code", "KEY_REUSED"));
    } else if (List.of("response_lost", "unresolvable").contains(behaviour)) {
      Thread.sleep(silence);
    } else {
      answer(exchange, 200, view(execution));
    }
  }

  private void lookUp(HttpExchange exchange, String key) throws IOException {
    Execution execution = executed(key);
    if (execution == null) {
      answer(exchange, 404, Map.of("code", "NOT_FOUND"));
    } else if (behaviour(execution.paymentMethodToken(), execution.refundOf() != null)
        .equals("unresolvable")) {
      answer(exchange, 503, Map.of("code", "TRY_AGAIN"));
    } else {
      answer(exchange, 200, view(execution));
    }
  }

  /**
   * What the token of a charge asks for. Tokens starting with tok_test_refund_ are charged normally
   * and act up when the charge is refunded; all others are refunded normally.
   */
  private static String behaviour(String token, boolean refund) {
    boolean aboutRefunds = token.startsWith(REFUND_TOKEN);
    if (refund != aboutRefunds) {
      return "visa_approved";
    }
    return token.substring((aboutRefunds ? REFUND_TOKEN : "tok_test_").length());
  }

  private synchronized int countSubmission(String key) {
    return submissions.merge(key, 1, Integer::sum);
  }

  private synchronized String tokenOfCharge(String reference) {
    return charge(reference).map(Execution::paymentMethodToken).orElse("tok_test_visa_approved");
  }

  private Optional<Execution> charge(String reference) {
    return executed.values().stream()
        .filter(e -> e.refundOf() == null && e.reference().equals(reference))
        .findFirst();
  }

  /** Executes a key once and returns the original result ever after. */
  private synchronized Execution execute(
      String key, long amount, String currency, String token, String refundOf) throws IOException {
    Execution earlier = executed.get(key);
    if (earlier != null) {
      return earlier;
    }
    String code = refundOf == null ? judgeCharge(token) : judgeRefund(refundOf, amount, currency);
    String success = refundOf == null ? "CAPTURED" : "REFUNDED";
    var execution =
        new Execution(
            key,
            amount,
            currency,
            token,
            refundOf,
            "sim_" + UUID.randomUUID(),
            code.equals(APPROVED) ? success : "DECLINED",
            code,
            Instant.now().toString());
    Files.writeString(
        journal,
        JSON.writeValueAsString(execution) + "\n",
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND);
    executed.put(key, execution);
    return execution;
  }

  private static String judgeCharge(String token) {
    return switch (behaviour(token, false)) {
      case "visa_approved", "transient_error", "response_lost", "request_lost", "unresolvable" ->
          APPROVED;
      case "visa_declined" -> "INSUFFICIENT_FUNDS";
      default -> "UNKNOWN_TOKEN";
    };
  }

  /** A provider guards its own money too: it never refunds more than it charged. */
  private String judgeRefund(String chargeReference, long amount, String currency) {
    Execution charge = charge(chargeReference).orElse(null);
    if (charge == null
        || !charge.status().equals("CAPTURED")
        || !charge.currency().equals(currency)) {
      return "UNKNOWN_CHARGE";
    }
    if (behaviour(charge.paymentMethodToken(), true).equals("declined")) {
      return "REFUND_REFUSED";
    }
    long refunded =
        executed.values().stream()
            .filter(e -> chargeReference.equals(e.refundOf()) && e.status().equals("REFUNDED"))
            .mapToLong(Execution::amountMinor)
            .sum();
    return refunded + amount > charge.amountMinor() ? "EXCEEDS_CHARGE" : APPROVED;
  }

  private static Map<String, String> view(Execution execution) {
    return Map.of(
        "reference", execution.reference(),
        "status", execution.status(),
        "code", execution.code());
  }

  private static void answer(HttpExchange exchange, int status, Object body) throws IOException {
    byte[] json = JSON.writeValueAsBytes(body);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, json.length);
    exchange.getResponseBody().write(json);
    exchange.close();
  }
}
