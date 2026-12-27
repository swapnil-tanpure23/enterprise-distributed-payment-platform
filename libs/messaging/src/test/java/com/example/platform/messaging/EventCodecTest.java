package com.example.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class EventCodecTest {

  private static final String EXAMPLE = example("payment.created");

  private final EventCodec codec = new EventCodec();

  @Test
  void publishedExampleRoundTrips() {
    EventEnvelope event = codec.read(EXAMPLE);

    assertThat(codec.data(event, JsonNode.class).path("amountMinor").asLong()).isEqualTo(12_550);
    assertThat(codec.read(codec.write(event))).isEqualTo(event);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "risk.evaluation.requested",
        "risk.evaluation.completed",
        "risk.review.completed",
        "processor.operation.requested",
        "processor.operation.unknown",
        "processor.operation.completed",
        "processor.resolution.requested",
        "ledger.posting.requested",
        "ledger.posting.completed",
        "payment.status.changed",
        "refund.status.changed"
      })
  void everyPublishedExampleFollowsItsContract(String type) {
    EventEnvelope event = codec.read(example(type));

    assertThat(event.eventType()).isEqualTo(type);
    assertThat(codec.data(event, JsonNode.class).has("paymentId")).isTrue();
  }

  @Test
  void optionalFieldsAddedLaterAreIgnored() {
    String newer =
        EXAMPLE
            .replace("\"producer\"", "\"region\": \"in-1\", \"producer\"")
            .replace("\"currency\"", "\"channel\": \"web\", \"currency\"");

    assertThat(codec.data(codec.read(newer), JsonNode.class).path("channel").asText())
        .isEqualTo("web");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      value = {
        "\"eventId\": \"7fda7b91|\"eventId\": \"nonsense",
        "\"eventType\": \"payment.created\"|\"eventType\": \"../secrets\"",
        "\"correlationId\": \"corr-123\"|\"correlationId\": \"a\\nb\"",
        "\"aggregateVersion\": 0,|",
        "{|[",
      })
  void malformedEnvelopeIsRejected(String original, String replacement) {
    String broken = EXAMPLE.replace(original, replacement == null ? "" : replacement);

    assertThat(broken).isNotEqualTo(EXAMPLE);
    assertThatThrownBy(() -> codec.read(broken)).isInstanceOf(InvalidEventException.class);
  }

  @Test
  void emptyMessageIsRejected() {
    assertThatThrownBy(() -> codec.read(null)).isInstanceOf(InvalidEventException.class);
    assertThatThrownBy(() -> codec.read("")).isInstanceOf(InvalidEventException.class);
  }

  @Test
  void invalidDataIsRejectedWithoutQuotingIt() {
    EventEnvelope event = codec.read(EXAMPLE.replace("12550", "\"4111111111111111\""));

    assertThatThrownBy(() -> codec.data(event, JsonNode.class))
        .isInstanceOf(InvalidEventException.class)
        .hasMessageContaining("amountMinor")
        .hasMessageNotContaining("4111111111111111");
  }

  @Test
  void unknownVersionIsRejectedRatherThanGuessedAt() {
    EventEnvelope event =
        codec.read(EXAMPLE.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"));

    assertThatThrownBy(() -> codec.data(event, JsonNode.class))
        .isInstanceOf(InvalidEventException.class)
        .hasMessageContaining("payment.created.v2");
  }

  @Test
  void relayBackoffGrowsAndIsCapped() {
    for (int i = 0; i < 100; i++) {
      assertThat(OutboxRelay.backoff(1)).isBetween(Duration.ofMillis(500), Duration.ofSeconds(1));
      assertThat(OutboxRelay.backoff(4)).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(8));
      assertThat(OutboxRelay.backoff(1_000))
          .isBetween(Duration.ofSeconds(30), Duration.ofSeconds(60));
    }
  }

  private static String example(String type) {
    try (var in =
        EventCodecTest.class.getResourceAsStream(
            "/contracts/events/examples/" + type + ".v1.json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
