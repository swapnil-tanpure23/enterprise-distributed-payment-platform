package com.example.platform.test;

import com.example.platform.kernel.CurrencyCode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands in for Merchant Service over real HTTP. Every answer is checked against Merchant Service's
 * published contract, so the stub cannot drift from the real one.
 */
public final class MerchantServiceStub {

  public record Merchant(
      UUID id,
      String apiKey,
      String status,
      CurrencyCode currency,
      long perTransaction,
      long daily) {}

  private static final OpenApiContract CONTRACT = OpenApiContract.load("merchant-service.v1.yaml");
  private static final SecureRandom RANDOM = new SecureRandom();

  private final Map<String, Merchant> byKey = new ConcurrentHashMap<>();
  private final HttpServer server;
  public final AtomicInteger calls = new AtomicInteger();
  public volatile boolean failing;

  public MerchantServiceStub() {
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/internal/v1/credentials/verify",
        exchange -> {
          calls.incrementAndGet();
          String request =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          byte[] body = answer(request).getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(failing ? 500 : 200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
  }

  public String baseUrl() {
    return "http://localhost:" + server.getAddress().getPort();
  }

  public Merchant merchant(long perTransaction, long daily) {
    byte[] prefix = new byte[6];
    byte[] secret = new byte[32];
    RANDOM.nextBytes(prefix);
    RANDOM.nextBytes(secret);
    String key =
        "ppk_"
            + HexFormat.of().formatHex(prefix)
            + "."
            + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    return put(
        new Merchant(UUID.randomUUID(), key, "ACTIVE", CurrencyCode.INR, perTransaction, daily));
  }

  public Merchant put(Merchant merchant) {
    byKey.put(merchant.apiKey(), merchant);
    return merchant;
  }

  private String answer(String request) {
    String key = request.replaceAll(".*\"apiKey\":\"([^\"]*)\".*", "$1");
    Merchant m = byKey.get(key);
    String body =
        m == null
            ? "{\"valid\":false}"
            : """
              {"valid":true,"merchant":{"id":"%s","status":"%s","currency":"%s",
               "perTransactionLimitMinor":%d,"dailyLimitMinor":%d}}
              """
                .formatted(m.id(), m.status(), m.currency(), m.perTransaction(), m.daily());
    CONTRACT.assertMatches("VerifyResponse", body);
    return body;
  }
}
