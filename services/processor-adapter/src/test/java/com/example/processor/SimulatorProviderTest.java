package com.example.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.processor.adapter.outbound.provider.SimulatorProviderFactory;
import com.example.processor.domain.model.Operation;
import com.example.processor.domain.port.PaymentProvider;
import com.example.processor.domain.port.PaymentProvider.Ambiguous;
import com.example.processor.domain.port.PaymentProvider.Executed;
import com.example.processor.domain.port.PaymentProvider.NotExecuted;
import com.example.processor.domain.port.PaymentProvider.NotFound;
import com.example.processor.domain.port.PaymentProvider.Result;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What each provider answer is taken to mean. Mistaking one for "not executed" loses money. */
class SimulatorProviderTest {

  private static final Operation CHARGE =
      new Operation(
          UUID.randomUUID(),
          UUID.randomUUID(),
          Operation.Type.CHARGE,
          100,
          "INR",
          "tok_test_visa_approved",
          null);

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "200|{\"status\":\"CAPTURED\",\"reference\":\"r\",\"code\":\"APPROVED\"}|Executed|Executed",
        "200|{\"status\":\"CAPTURED\"}|Ambiguous|Ambiguous",
        "200|{\"status\":\"PENDING\",\"reference\":\"r\"}|Ambiguous|Ambiguous",
        "200|not json|Ambiguous|Ambiguous",
        "400|{}|Executed|Ambiguous",
        "404|{}|Ambiguous|NotFound",
        "409|{}|Ambiguous|Ambiguous",
        "500|{}|Ambiguous|Ambiguous",
        "502|<html>|Ambiguous|Ambiguous",
        "503|{}|NotExecuted|Ambiguous",
      })
  void interpretsAnswers(int status, String body, String submitted, String lookedUp)
      throws Exception {
    HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          exchange.getRequestBody().readAllBytes();
          byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    try {
      PaymentProvider provider = provider(server.getAddress().getPort());
      assertThat(name(provider.submit(CHARGE))).isEqualTo(submitted);
      assertThat(name(provider.lookUp(CHARGE))).isEqualTo(lookedUp);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void providerThatCannotBeReachedDidNotCharge() throws Exception {
    int closedPort;
    try (var socket = new ServerSocket(0)) {
      closedPort = socket.getLocalPort();
    }
    assertThat(provider(closedPort).submit(CHARGE)).isEqualTo(new NotExecuted("UNREACHABLE"));
    assertThat(provider(closedPort).lookUp(CHARGE)).isEqualTo(new Ambiguous("UNREACHABLE"));
  }

  @Test
  void connectionThatBreaksAfterTheRequestIsAmbiguous() throws Exception {
    try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      var server =
          Thread.ofVirtual()
              .start(
                  () -> {
                    try (var connection = socket.accept()) {
                      connection.getInputStream().read();
                    } catch (java.io.IOException e) {
                      throw new java.io.UncheckedIOException(e);
                    }
                  });
      assertThat(provider(socket.getLocalPort()).submit(CHARGE)).isInstanceOf(Ambiguous.class);
      server.join();
    }
  }

  private static PaymentProvider provider(int port) {
    return SimulatorProviderFactory.create("http://localhost:" + port);
  }

  private static String name(Result result) {
    return switch (result) {
      case Executed e -> "Executed";
      case NotExecuted n -> "NotExecuted";
      case Ambiguous a -> "Ambiguous";
      case NotFound n -> "NotFound";
    };
  }
}
