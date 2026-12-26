package com.example.platform.messaging;

import com.example.platform.messaging.OutboxStore.Claimed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.propagation.Propagator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes outbox events and marks them published once the broker acknowledges them.
 *
 * <p>Delivery is at least once. If the relay stops between the acknowledgement and the update, the
 * event is published again with the same ID, and consumers discard the repeat.
 */
public class OutboxRelay {

  private static final Logger LOG = LoggerFactory.getLogger(OutboxRelay.class);
  private static final Duration MAX_BACKOFF = Duration.ofSeconds(60);

  private final OutboxStore store;
  private final KafkaOperations<String, String> kafka;
  private final Propagator propagator;
  private final OutboxProperties properties;
  private final Counter published;
  private final Counter failed;

  public OutboxRelay(
      OutboxStore store,
      KafkaOperations<String, String> kafka,
      Propagator propagator,
      OutboxProperties properties,
      MeterRegistry meters) {
    this.store = store;
    this.kafka = kafka;
    this.propagator = propagator;
    this.properties = properties;
    this.published = meters.counter("outbox.published");
    this.failed = meters.counter("outbox.publish.failures");
  }

  @Scheduled(fixedDelayString = "${app.outbox.poll-interval}")
  void poll() {
    try {
      int count;
      do {
        count = publishBatch();
      } while (count > 0);
    } catch (DataAccessException e) {
      LOG.warn("Cannot reach the outbox table: {}", e.getMessage());
    }
  }

  /** Publishes one batch and returns how many events the broker acknowledged. */
  public int publishBatch() {
    List<Claimed> batch = store.claim(properties.batchSize(), properties.lease());
    Map<Claimed, CompletableFuture<?>> sent = new LinkedHashMap<>();
    List<UUID> unsent = new ArrayList<>();
    boolean brokerReachable = true;
    for (Claimed event : batch) {
      if (brokerReachable) {
        CompletableFuture<?> result = send(event);
        sent.put(event, result);
        // An immediate failure means waiting for the broker timed out. Trying the rest would
        // repeat that wait for each event and outlast the lease.
        brokerReachable = !result.isCompletedExceptionally();
      } else {
        unsent.add(event.id());
      }
    }
    store.release(unsent);

    List<UUID> acknowledged = new ArrayList<>();
    sent.forEach(
        (event, result) -> {
          String error = await(result);
          if (error == null) {
            acknowledged.add(event.id());
          } else {
            Duration delay = backoff(event.attempt());
            store.markFailed(event.id(), error, delay);
            failed.increment();
            LOG.warn(
                "Event {} not published on attempt {}, retrying in {} ms: {}",
                event.id(),
                event.attempt(),
                delay.toMillis(),
                error);
          }
        });
    store.markPublished(acknowledged);
    published.increment(acknowledged.size());
    return acknowledged.size();
  }

  private CompletableFuture<?> send(Claimed event) {
    var message = new ProducerRecord<>(event.topic(), event.key(), event.payload());
    Span span = continueTrace(event).name("outbox publish").kind(Span.Kind.PRODUCER).start();
    try {
      propagator.inject(
          span.context(),
          message.headers(),
          (headers, name, value) ->
              headers.remove(name).add(name, value.getBytes(StandardCharsets.UTF_8)));
      return kafka
          .send(message)
          .whenComplete(
              (result, error) -> {
                if (error != null) {
                  span.error(error);
                }
                span.end();
              });
    } catch (RuntimeException e) {
      span.error(e);
      span.end();
      return CompletableFuture.failedFuture(e);
    }
  }

  /** Continues the trace of the request that recorded the event, long after that request ended. */
  private Span.Builder continueTrace(Claimed event) {
    return propagator.extract(
        event,
        (carrier, name) ->
            TraceParent.HEADER.equals(name) ? EventCodec.traceParentOf(carrier.payload()) : null);
  }

  /** Waits for the broker's answer. Returns null on success, otherwise a short error. */
  private String await(CompletableFuture<?> result) {
    try {
      result.get(properties.ackTimeout().toMillis(), TimeUnit.MILLISECONDS);
      return null;
    } catch (ExecutionException e) {
      return rootCause(e).toString();
    } catch (TimeoutException e) {
      return "No acknowledgement within " + properties.ackTimeout();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "Interrupted while waiting for the acknowledgement";
    }
  }

  /** Doubles from one second up to a minute, with jitter so that relays do not retry in step. */
  static Duration backoff(int attempt) {
    long ceiling = Math.min(MAX_BACKOFF.toMillis(), 1_000L << Math.min(attempt - 1, 10));
    return Duration.ofMillis(ThreadLocalRandom.current().nextLong(ceiling / 2, ceiling + 1));
  }

  private static Throwable rootCause(Throwable error) {
    Throwable cause = error;
    while (cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause;
  }
}
