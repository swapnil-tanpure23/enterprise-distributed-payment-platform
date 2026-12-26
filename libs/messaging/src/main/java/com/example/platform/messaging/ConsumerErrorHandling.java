package com.example.platform.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.SQLTransientException;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer.HeaderNames.HeadersToAdd;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Decides what happens to a message whose processing failed:
 *
 * <ul>
 *   <li>It breaks its contract: dead-letter at once.
 *   <li>Our database is unavailable: retry until it returns. Every message would fail the same way,
 *       so giving up would move good messages to the dead-letter topic.
 *   <li>Anything else: retry a few times, then dead-letter.
 * </ul>
 *
 * <p>The offset moves on only after success or once the dead-letter topic has the message.
 */
final class ConsumerErrorHandling {

  static final String EVENT_ID = "x-event-id";
  static final String ERROR_CATEGORY = "x-error-category";
  static final String ERROR_DETAIL = "x-error-detail";
  static final String FIRST_FAILED_AT = "x-first-failed-at";
  static final String LAST_FAILED_AT = "x-last-failed-at";

  private ConsumerErrorHandling() {}

  static DefaultErrorHandler create(
      KafkaOperations<String, String> kafka,
      EventCodec codec,
      ConsumerRetryProperties retry,
      MeterRegistry meters,
      Clock clock) {
    var firstFailures = new FirstFailures(clock);
    var deadLetters = new DeadLetterPublishingRecoverer(kafka, ConsumerErrorHandling::destination);
    deadLetters.setHeadersFunction(
        (message, error) -> describe(message, error, codec, firstFailures, clock));
    deadLetters.excludeHeader(HeadersToAdd.EX_STACKTRACE, HeadersToAdd.EX_MSG);

    var handler =
        new DefaultErrorHandler(
            (message, error) -> {
              deadLetters.accept(message, error);
              meters
                  .counter(
                      "messages.dead.lettered",
                      "topic",
                      message.topic(),
                      "category",
                      category(error))
                  .increment();
            });
    handler.setBackOffFunction(
        (message, error) -> {
          if (causedBy(error, InvalidEventException.class)) {
            return new FixedBackOff(0, 0);
          }
          if (databaseUnavailable(error)) {
            var untilItReturns = new ExponentialBackOff();
            untilItReturns.setInitialInterval(retry.initialInterval().toMillis());
            untilItReturns.setMaxInterval(retry.maxInterval().toMillis());
            untilItReturns.setMultiplier(2);
            return untilItReturns;
          }
          var limited = new ExponentialBackOffWithMaxRetries(retry.maxRetries());
          limited.setInitialInterval(retry.initialInterval().toMillis());
          limited.setMaxInterval(retry.maxInterval().toMillis());
          limited.setMultiplier(2);
          return limited;
        });
    // A new kind of failure starts its own policy: an outage must not use up the limited retries.
    handler.setResetStateOnExceptionChange(true);
    handler.setRetryListeners(firstFailures);
    return handler;
  }

  /** Each consumer group owns its dead letters: {@code <source topic>.<group>.dlq}. */
  private static TopicPartition destination(ConsumerRecord<?, ?> message, Exception error) {
    if (error instanceof ListenerExecutionFailedException failed && failed.getGroupId() != null) {
      return new TopicPartition(message.topic() + "." + failed.getGroupId() + ".dlq", -1);
    }
    throw new IllegalStateException("The failing consumer group is unknown", error);
  }

  private static Headers describe(
      ConsumerRecord<?, ?> message,
      Exception error,
      EventCodec codec,
      FirstFailures firstFailures,
      Clock clock) {
    Instant now = clock.instant();
    var headers = new RecordHeaders();
    add(headers, EVENT_ID, eventId(message, codec));
    add(headers, ERROR_CATEGORY, category(error));
    add(headers, ERROR_DETAIL, detail(error));
    add(headers, FIRST_FAILED_AT, firstFailures.of(message, now).toString());
    add(headers, LAST_FAILED_AT, now.toString());
    return headers;
  }

  private static String category(Throwable error) {
    return causedBy(error, InvalidEventException.class) ? "INVALID_EVENT" : "RETRIES_EXHAUSTED";
  }

  private static String eventId(ConsumerRecord<?, ?> message, EventCodec codec) {
    try {
      return codec.read((String) message.value()).eventId().toString();
    } catch (InvalidEventException e) {
      return "unknown";
    }
  }

  /** Only our own messages are safe to copy. Others may quote the data that caused them. */
  private static String detail(Throwable error) {
    Throwable cause = error;
    while (cause.getCause() != null && !(cause instanceof InvalidEventException)) {
      cause = cause.getCause();
    }
    return cause instanceof InvalidEventException ? cause.getMessage() : cause.getClass().getName();
  }

  private static boolean databaseUnavailable(Throwable error) {
    return causedBy(error, TransientDataAccessException.class)
        || causedBy(error, RecoverableDataAccessException.class)
        || causedBy(error, DataAccessResourceFailureException.class)
        || causedBy(error, CannotCreateTransactionException.class)
        || causedBy(error, SQLTransientException.class);
  }

  private static boolean causedBy(Throwable error, Class<? extends Throwable> type) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (type.isInstance(cause)) {
        return true;
      }
    }
    return false;
  }

  private static void add(Headers headers, String name, String value) {
    headers.add(name, value.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * When each partition's current message first failed. A partition is processed in order, so one
   * entry each is enough. A restart forgets it, and counting then starts again.
   */
  private static final class FirstFailures implements RetryListener {

    private record Failure(long offset, Instant at) {}

    private final Map<TopicPartition, Failure> byPartition = new ConcurrentHashMap<>();
    private final Clock clock;

    FirstFailures(Clock clock) {
      this.clock = clock;
    }

    @Override
    public void failedDelivery(ConsumerRecord<?, ?> message, Exception error, int attempt) {
      of(message, clock.instant());
    }

    Instant of(ConsumerRecord<?, ?> message, Instant now) {
      return byPartition
          .compute(
              new TopicPartition(message.topic(), message.partition()),
              (partition, known) ->
                  known != null && known.offset() == message.offset()
                      ? known
                      : new Failure(message.offset(), now))
          .at();
    }
  }
}
