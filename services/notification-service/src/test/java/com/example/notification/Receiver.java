package com.example.notification;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** The servers of several merchants, one per path. */
final class Receiver {

  record Request(String id, String timestamp, String signature, String body) {}

  /** How one merchant's server behaves and what it got. */
  static final class Site {
    final String url;
    final List<Request> received = new CopyOnWriteArrayList<>();
    final AtomicInteger atOnce = new AtomicInteger();
    final AtomicInteger mostAtOnce = new AtomicInteger();

    /** Statuses for the next webhooks. After these, or without any, the answer is 200. */
    final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();

    volatile int always = 200;
    volatile long delay;
    volatile String challengeAnswer;

    private Site(String url) {
      this.url = url;
    }
  }

  private final Map<String, Site> sites = new ConcurrentHashMap<>();
  private final HttpServer server;

  Receiver() {
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          try (exchange) {
            Site site = sites.get(exchange.getRequestURI().getPath());
            String body =
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] answer = "{}".getBytes(StandardCharsets.UTF_8);
            int status;
            if (body.contains("webhook.verification")) {
              status = site.always;
              answer = challengeAnswer(site, body).getBytes(StandardCharsets.UTF_8);
            } else {
              var headers = exchange.getRequestHeaders();
              site.received.add(
                  new Request(
                      headers.getFirst("webhook-id"),
                      headers.getFirst("webhook-timestamp"),
                      headers.getFirst("webhook-signature"),
                      body));
              site.mostAtOnce.accumulateAndGet(site.atOnce.incrementAndGet(), Math::max);
              Thread.sleep(site.delay);
              site.atOnce.decrementAndGet();
              Integer next = site.statuses.poll();
              status = next == null ? site.always : next;
            }
            exchange.sendResponseHeaders(status, answer.length);
            exchange.getResponseBody().write(answer);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    server.start();
  }

  Site site(String name) {
    return sites.computeIfAbsent(
        "/" + name, path -> new Site("http://localhost:" + server.getAddress().getPort() + path));
  }

  private static String challengeAnswer(Site site, String body) {
    return site.challengeAnswer != null
        ? site.challengeAnswer
        : body.replaceAll(".*(\"challenge\":\"[^\"]*\").*", "{$1}");
  }
}
