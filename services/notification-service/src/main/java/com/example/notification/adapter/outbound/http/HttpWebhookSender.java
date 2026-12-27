package com.example.notification.adapter.outbound.http;

import com.example.notification.application.WebhookProperties;
import com.example.notification.domain.port.WebhookSender;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.io.Closer;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Calls servers that merchants name, which may be hostile. It follows no redirects, uses no proxy,
 * keeps no cookies, reads little of the answer, and gives up after a fixed time in total.
 */
@Component
class HttpWebhookSender implements WebhookSender, DisposableBean {

  private static final Logger LOG = LoggerFactory.getLogger(HttpWebhookSender.class);
  private static final int MAX_ANSWER_BYTES = 4_096;

  private final CloseableHttpClient http;
  private final Duration timeout;
  private final ScheduledExecutorService deadlines =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("webhook-deadlines").factory());

  @Autowired
  HttpWebhookSender(WebhookProperties properties) {
    this(
        properties,
        properties.allowInsecureTargets()
            ? SystemDefaultDnsResolver.INSTANCE
            : new GuardedDnsResolver(SystemDefaultDnsResolver.INSTANCE));
    if (properties.allowInsecureTargets()) {
      LOG.warn("Webhooks may go to http and private addresses. Never allow this in production.");
    }
  }

  HttpWebhookSender(WebhookProperties properties, DnsResolver dns) {
    this.timeout = properties.timeout();
    Timeout perRead = Timeout.of(properties.timeout());
    var connections =
        PoolingHttpClientConnectionManagerBuilder.create()
            .setDnsResolver(dns)
            .setMaxConnTotal(properties.concurrency() * 2)
            .setMaxConnPerRoute(properties.concurrency() * 2)
            .setDefaultConnectionConfig(
                ConnectionConfig.custom()
                    .setConnectTimeout(Timeout.of(properties.connectTimeout()))
                    .setSocketTimeout(perRead)
                    .build())
            .build();
    this.http =
        HttpClients.custom()
            .setConnectionManager(connections)
            .setDefaultRequestConfig(
                RequestConfig.custom()
                    .setResponseTimeout(perRead)
                    .setConnectionRequestTimeout(perRead)
                    .build())
            // Kept for no time at all, so every request resolves and checks the host again. Calling
            // connections not reusable would have the same effect, but end them with a reset.
            .setConnectionReuseStrategy((request, response, context) -> true)
            .setKeepAliveStrategy((response, context) -> null)
            .setUserAgent("Payment-Platform-Webhooks/1")
            .disableRedirectHandling()
            .disableAutomaticRetries()
            .disableCookieManagement()
            .disableAuthCaching()
            .disableContentCompression()
            .build();
  }

  @Override
  public Result send(URI url, Map<String, String> headers, String body, boolean readAnswer) {
    var request = new HttpPost(url);
    headers.forEach(request::setHeader);
    request.setHeader("Connection", "close");
    request.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
    var deadline = deadlines.schedule(request::cancel, timeout.toMillis(), TimeUnit.MILLISECONDS);
    ClassicHttpResponse response = null;
    boolean complete = false;
    try {
      response = http.executeOpen(null, request, null);
      int status = response.getCode();
      if (status / 100 != 2) {
        return new Result(status, "HTTP_ERROR", null);
      }
      byte[] beginning = beginning(response, readAnswer);
      complete = beginning.length < MAX_ANSWER_BYTES;
      return new Result(
          status, null, readAnswer ? new String(beginning, StandardCharsets.UTF_8) : null);
    } catch (IOException | RuntimeException e) {
      return new Result(null, request.isCancelled() ? "TIMEOUT" : code(e), null);
    } finally {
      deadline.cancel(false);
      if (!complete) {
        request.cancel(); // Closing alone would first read the rest, which may never end.
      }
      Closer.closeQuietly(response);
    }
  }

  /**
   * Reads even an answer that nobody needs. Otherwise closing the connection would look like an
   * error to the merchant's server.
   */
  private static byte[] beginning(ClassicHttpResponse response, boolean needed) throws IOException {
    if (response.getEntity() == null) {
      return new byte[0];
    }
    try {
      return response.getEntity().getContent().readNBytes(MAX_ANSWER_BYTES);
    } catch (IOException e) {
      if (needed) {
        throw e;
      }
      return new byte[MAX_ANSWER_BYTES]; // Incomplete, but the status has said enough.
    }
  }

  /** Merchants see these codes, so they must not tell anything about our network. */
  private static String code(Exception error) {
    return switch (error) {
      // The same for unknown and for private hosts. Otherwise one could look up internal names.
      case UnknownHostException e -> "HOST_NOT_ALLOWED";
      case SocketTimeoutException e -> "TIMEOUT";
      case ConnectException e -> "CONNECTION_FAILED";
      case SSLException e -> "TLS_FAILED";
      default -> "NO_VALID_ANSWER";
    };
  }

  @Override
  public void destroy() throws IOException {
    deadlines.shutdownNow();
    http.close();
  }
}
