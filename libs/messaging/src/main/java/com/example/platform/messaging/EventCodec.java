package com.example.platform.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Converts events to and from JSON, checking each against its published schema in both directions.
 * It has its own JSON settings, so a service's HTTP settings cannot change the event format.
 */
public class EventCodec {

  private static final String CONTRACTS = "contracts/events/";
  private static final String ENVELOPE = "event-envelope.v1";

  private static final ObjectMapper PLAIN = new ObjectMapper();

  private final ObjectMapper json =
      JsonMapper.builder()
          .addModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
          .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .build();
  private final JsonSchemaFactory schemas =
      JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
  private final Map<String, JsonSchema> loaded = new ConcurrentHashMap<>();

  /** Serializes an event, or fails if it breaks the contract it claims to follow. */
  public String write(EventEnvelope event) {
    JsonNode tree = json.valueToTree(event);
    check(ENVELOPE, tree);
    check(contractOf(event), tree);
    return tree.toString();
  }

  /** Reads any event's envelope. Its data is not checked until {@link #data} is called. */
  public EventEnvelope read(String message) {
    if (message == null) {
      throw new InvalidEventException("The message is empty");
    }
    try {
      JsonNode tree = json.readTree(message);
      check(ENVELOPE, tree);
      return json.treeToValue(tree, EventEnvelope.class);
    } catch (JsonProcessingException e) {
      throw new InvalidEventException("The message is not a JSON event"); // The cause quotes input.
    }
  }

  /** Reads the data of an event this consumer handles, checking the event's own schema. */
  public <T> T data(EventEnvelope event, Class<T> type) {
    check(contractOf(event), json.valueToTree(event));
    try {
      return json.treeToValue(event.data(), type);
    } catch (JsonProcessingException e) {
      throw new InvalidEventException("The event data does not fit " + type.getSimpleName());
    }
  }

  public JsonNode toJson(Object data) {
    return json.valueToTree(data);
  }

  /** Reads the trace context of a stored event without validating the rest again. */
  static String traceParentOf(String storedEvent) {
    try {
      return PLAIN.readTree(storedEvent).path(TraceParent.HEADER).textValue();
    } catch (JsonProcessingException e) {
      return null; // Tracing must never stop an event from being published.
    }
  }

  private static String contractOf(EventEnvelope event) {
    return event.eventType() + ".v" + event.schemaVersion();
  }

  private void check(String contract, JsonNode tree) {
    var problems = loaded.computeIfAbsent(contract, this::load).validate(tree);
    if (!problems.isEmpty()) {
      throw new InvalidEventException(
          problems.stream()
              .map(p -> p.getInstanceLocation() + " fails " + p.getType())
              .sorted()
              .collect(Collectors.joining(", ", "Contract " + contract + " violated: ", "")));
    }
  }

  // The envelope schema restricts event types to letters and dots, so this stays in CONTRACTS.
  private JsonSchema load(String contract) {
    String path = CONTRACTS + contract + ".schema.json";
    if (EventCodec.class.getClassLoader().getResource(path) == null) {
      throw new InvalidEventException("Unknown event contract " + contract);
    }
    return schemas.getSchema(
        SchemaLocation.of("classpath:" + path),
        SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build());
  }
}
