package com.example.notification.adapter.outbound.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.notification.TestProperties;
import com.example.notification.domain.port.WebhookSender.Result;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Plays servers that merchants could name, honest and hostile ones. */
class HttpWebhookSenderTest {

  private final AtomicInteger requests = new AtomicInteger();
  private HttpServer server;
  private HttpWebhookSender sender;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.start();
    sender = sender(SystemDefaultDnsResolver.INSTANCE);
  }

  @AfterEach
  void stop() throws IOException {
    sender.destroy();
    server.stop(0);
  }

  // --- Where it connects to ---

  @ParameterizedTest
  @ValueSource(strings = {"localhost", "127.0.0.1", "2130706433", "0.0.0.0", "[::1]"})
  void neverConnectsToItsOwnMachine(String host) throws IOException {
    serve("/", exchange -> answer(exchange, 200, "{}"));
    try (var guarded = new Closing(new GuardedDnsResolver(SystemDefaultDnsResolver.INSTANCE))) {
      assertThat(guarded.sender().send(url(host), Map.of(), "{}", false).errorCode())
          .isEqualTo("HOST_NOT_ALLOWED");
    }
    assertThat(requests).hasValue(0);
  }

  @Test
  void oneBadAddressAmongGoodOnesIsRefused() throws IOException {
    DnsResolver mixed = answering("1.1.1.1", "10.0.0.1");
    try (var guarded = new Closing(new GuardedDnsResolver(mixed))) {
      assertThat(guarded.sender().send(url("shop.example"), Map.of(), "{}", false).errorCode())
          .isEqualTo("HOST_NOT_ALLOWED");
    }
  }

  @Test
  void hostWithManyAddressesGetsOnlyAFewTries() throws IOException {
    String[] many = Collections.nCopies(200, "1.1.1.1").toArray(String[]::new);

    assertThat(new GuardedDnsResolver(answering(many)).resolve("shop.example")).hasSize(3);
  }

  /**
   * One lookup per request means that the address that was checked is the one connected to. With a
   * second lookup in between, a host could pass the check and then lead somewhere else.
   */
  @Test
  void everyRequestLooksTheHostUpExactlyOnceAndChecksIt() throws IOException {
    serve("/", exchange -> answer(exchange, 200, "{}"));
    var lookups = new AtomicInteger();
    DnsResolver counting =
        new FixedResolver(
            () -> {
              lookups.incrementAndGet();
              return "127.0.0.1";
            });
    try (var guarded = new Closing(new GuardedDnsResolver(counting))) {
      for (int i = 0; i < 3; i++) {
        assertThat(guarded.sender().send(url("shop.example"), Map.of(), "{}", false).errorCode())
            .isEqualTo("HOST_NOT_ALLOWED");
      }
    }
    assertThat(lookups).hasValue(3);
    assertThat(requests).hasValue(0);
  }

  @Test
  void unknownHostLooksTheSameAsAPrivateOne() throws IOException {
    DnsResolver unknown =
        new FixedResolver(
            () -> {
              throw new UnknownHostException("payments-db.internal");
            });
    try (var guarded = new Closing(new GuardedDnsResolver(unknown))) {
      Result result = guarded.sender().send(url("payments-db.internal"), Map.of(), "{}", false);
      assertThat(result).isEqualTo(new Result(null, "HOST_NOT_ALLOWED", null));
    }
  }

  // --- What it makes of answers ---

  @Test
  void sendsTheBodyAndHeadersAsGiven() throws IOException {
    var seen = new StringBuffer();
    serve(
        "/",
        exchange -> {
          seen.append(exchange.getRequestMethod())
              .append(' ')
              .append(exchange.getRequestHeaders().getFirst("webhook-id"))
              .append(' ')
              .append(exchange.getRequestHeaders().getFirst("Content-Type"))
              .append(' ')
              .append(new String(exchange.getRequestBody().readAllBytes(), "UTF-8"));
          answer(exchange, 204, "");
        });

    Result result = send(Map.of("webhook-id", "evt_1"), "{\"name\":\"Zoë\"}");

    assertThat(result).isEqualTo(new Result(204, null, null));
    assertThat(seen.toString()).startsWith("POST evt_1 application/json").endsWith("Zoë\"}");
  }

  @ParameterizedTest
  @ValueSource(ints = {301, 307, 400, 404, 410, 429, 500, 503})
  void everythingButSuccessIsAFailure(int status) throws IOException {
    serve("/", exchange -> answer(exchange, status, ""));

    assertThat(send(Map.of(), "{}")).isEqualTo(new Result(status, "HTTP_ERROR", null));
  }

  @ParameterizedTest
  @ValueSource(ints = {301, 302, 303, 307, 308})
  void redirectsAreNotFollowed(int status) throws IOException {
    var followed = new AtomicInteger();
    serve(
        "/",
        exchange -> {
          exchange.getResponseHeaders().add("Location", url("localhost").resolve("/x").toString());
          answer(exchange, status, "");
        });
    serve(
        "/x",
        exchange -> {
          followed.incrementAndGet();
          answer(exchange, 200, "");
        });

    assertThat(send(Map.of(), "{}").errorCode()).isEqualTo("HTTP_ERROR");
    assertThat(followed).hasValue(0);
  }

  @Test
  void anAnswerThatDripsInForeverEndsAtTheDeadline() throws IOException {
    serve(
        "/",
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          for (int i = 0; i < 100; i++) {
            exchange.getResponseBody().write(' ');
            exchange.getResponseBody().flush();
            pause(100);
          }
        });
    long started = System.nanoTime();

    Result result = sender.send(url("localhost"), Map.of(), "{}", true);

    assertThat(result.errorCode()).isEqualTo("TIMEOUT");
    assertThat(send(Map.of(), "{}"))
        .as("the status is enough")
        .isEqualTo(new Result(200, null, null));
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
  }

  /** A reset would fill the merchant's logs with errors about webhooks that went well. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK",
        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nOK\r\n0\r\n\r\n",
        "HTTP/1.1 204 No Content\r\n\r\n"
      })
  void connectionEndsCleanlyAfterAnOrdinaryAnswer(String answer) throws Exception {
    try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var afterwards =
          executor.submit(
              () -> {
                try (var socket = listener.accept()) {
                  InputStream in = socket.getInputStream();
                  while (in.read() != '}') {} // The end of the request's body.
                  socket.getOutputStream().write(answer.getBytes("UTF-8"));
                  return in.read(); // Throws after a reset.
                }
              });

      URI url = URI.create("http://127.0.0.1:" + listener.getLocalPort() + "/");
      assertThat(sender.send(url, Map.of(), "{}", false).accepted()).isTrue();

      assertThat(afterwards.get()).isEqualTo(-1);
    }
  }

  @Test
  void silenceIsATimeout() throws IOException {
    serve("/", exchange -> pause(3_000));

    assertThat(send(Map.of(), "{}").errorCode()).isEqualTo("TIMEOUT");
  }

  @Test
  void onlyTheBeginningOfAnEndlessAnswerIsRead() throws IOException {
    serve(
        "/",
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          byte[] block = new byte[8_192];
          for (int i = 0; i < 100_000; i++) {
            exchange.getResponseBody().write(block);
          }
        });

    assertThat(sender.send(url("localhost"), Map.of(), "{}", true).body()).hasSize(4_096);
    assertThat(send(Map.of(), "{}").accepted()).as("the status is enough").isTrue();
  }

  @Test
  void closedPortIsAConnectionFailure() {
    URI url = url("localhost");
    server.stop(0);

    assertThat(sender.send(url, Map.of(), "{}", false).errorCode()).isEqualTo("CONNECTION_FAILED");
  }

  @Test
  void certificateThatNobodyVouchesForIsRefused(@TempDir Path directory) throws Exception {
    Path store = directory.resolve("self-signed.p12");
    var keytool =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "a",
                "-keyalg",
                "EC",
                "-dname",
                "CN=localhost",
                "-ext",
                "san=dns:localhost",
                "-storetype",
                "PKCS12",
                "-storepass",
                "password",
                "-keystore",
                store.toString())
            .redirectErrorStream(true)
            .start();
    keytool.getInputStream().readAllBytes();
    assertThat(keytool.waitFor()).isZero();
    KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      keys.load(in, "password".toCharArray());
    }
    var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    managers.init(keys, "password".toCharArray());
    SSLContext tls = SSLContext.getInstance("TLS");
    tls.init(managers.getKeyManagers(), null, null);
    var https = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    https.setHttpsConfigurator(new HttpsConfigurator(tls));
    https.createContext("/", exchange -> answer(exchange, 200, "{}"));
    https.start();
    try (var single = new Closing(answering("127.0.0.1"))) {
      URI url = URI.create("https://localhost:" + https.getAddress().getPort() + "/");
      assertThat(single.sender().send(url, Map.of(), "{}", false).errorCode())
          .isEqualTo("TLS_FAILED");
    } finally {
      https.stop(0);
    }
    assertThat(requests).hasValue(0);
  }

  // --- Helpers ---

  private interface Handler {
    void handle(HttpExchange exchange) throws IOException;
  }

  private interface Lookup {
    String address() throws UnknownHostException;
  }

  private record FixedResolver(Lookup lookup) implements DnsResolver {

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
      return new InetAddress[] {InetAddress.getByName(lookup.address())};
    }

    @Override
    public String resolveCanonicalHostname(String host) {
      return host;
    }
  }

  private record Closing(HttpWebhookSender sender) implements AutoCloseable {

    Closing(DnsResolver dns) {
      this(HttpWebhookSenderTest.sender(dns));
    }

    @Override
    public void close() throws IOException {
      sender.destroy();
    }
  }

  private static DnsResolver answering(String... addresses) {
    return new DnsResolver() {
      @Override
      public InetAddress[] resolve(String host) throws UnknownHostException {
        var result = new InetAddress[addresses.length];
        for (int i = 0; i < addresses.length; i++) {
          result[i] = InetAddress.getByName(addresses[i]);
        }
        return result;
      }

      @Override
      public String resolveCanonicalHostname(String host) {
        return host;
      }
    };
  }

  private static HttpWebhookSender sender(DnsResolver dns) {
    return new HttpWebhookSender(TestProperties.withKey(new byte[32]), dns);
  }

  private Result send(Map<String, String> headers, String body) {
    return sender.send(url("localhost"), headers, body, false);
  }

  private URI url(String host) {
    return URI.create("http://" + host + ":" + server.getAddress().getPort() + "/");
  }

  private void serve(String path, Handler handler) {
    server.createContext(
        path,
        exchange -> {
          requests.incrementAndGet();
          try (exchange) {
            handler.handle(exchange);
          }
        });
  }

  private static void answer(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes("UTF-8");
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  private static void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
