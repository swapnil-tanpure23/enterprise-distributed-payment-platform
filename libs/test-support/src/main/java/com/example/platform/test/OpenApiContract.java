package com.example.platform.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.nio.file.Path;

/**
 * Checks JSON against a schema in a published OpenAPI 3.1 document, whose schemas are plain JSON
 * Schema 2020-12.
 */
public final class OpenApiContract {

  private static final ObjectMapper JSON = new ObjectMapper();

  private final JsonNode document;

  private OpenApiContract(JsonNode document) {
    this.document = document;
  }

  /** Loads {@code contracts/openapi/<fileName>} from the repository root. */
  public static OpenApiContract load(String fileName) {
    String contracts = System.getProperty("contracts.dir", "../../contracts");
    Path path = Path.of(contracts, "openapi", fileName);
    try {
      return new OpenApiContract(new ObjectMapper(new YAMLFactory()).readTree(path.toFile()));
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read contract " + path.toAbsolutePath(), e);
    }
  }

  /** Fails when the body does not match {@code #/components/schemas/<schemaName>}. */
  public void assertMatches(String schemaName, String body) {
    JsonNode components = document.path("components");
    if (!components.path("schemas").has(schemaName)) {
      throw new AssertionError("The contract has no schema named " + schemaName);
    }
    var root = JSON.createObjectNode();
    root.put("$ref", "#/components/schemas/" + schemaName);
    root.set("components", components);
    JsonSchema schema =
        JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(
                root, SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build());
    try {
      var problems = schema.validate(JSON.readTree(body));
      if (!problems.isEmpty()) {
        throw new AssertionError(schemaName + " contract violated: " + problems + "\n" + body);
      }
    } catch (IOException e) {
      throw new AssertionError("Not JSON: " + body, e);
    }
  }
}
