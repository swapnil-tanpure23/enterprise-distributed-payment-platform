package com.example.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.platform.test.MerchantServiceStub;
import com.example.platform.test.TestDatabase;
import com.jayway.jsonpath.JsonPath;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Without any setting that loosens it, the service must not call into a private network. */
@SpringBootTest(properties = {"management.server.port=", "LOG_FORMAT="})
@AutoConfigureMockMvc
class SafeDefaultsTest {

  private static final MerchantServiceStub MERCHANTS = new MerchantServiceStub();

  @Autowired private MockMvc mvc;

  private final MerchantServiceStub.Merchant merchant = MERCHANTS.merchant(1_000, 1_000);

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "notification_defaults_test");
    registry.add("MERCHANT_SERVICE_URL", MERCHANTS::baseUrl);
    registry.add("NOTIFICATION_SERVICE_PASSWORD", () -> "test-only-password");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", () -> "localhost:1");
    registry.add("WEBHOOK_SECRETS_KEY", () -> Base64.getEncoder().encodeToString(new byte[32]));
    registry.add("spring.kafka.listener.auto-startup", () -> "false");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://shop.example/hooks",
        "https://localhost/hooks",
        "https://169.254.169.254/latest/meta-data"
      })
  void unsafeUrlIsRefused(String url) throws Exception {
    var response = send("", "{\"url\":\"" + url + "\"}");

    assertThat(response.getStatus()).isEqualTo(422);
    assertThat(JsonPath.<String>read(response.getContentAsString(), "$.code"))
        .isEqualTo("URL_NOT_ALLOWED");
  }

  /** The reserved domain ".invalid" never has an address, so nothing leaves this machine. */
  @Test
  void hostWithoutAPublicAddressCannotBeVerified() throws Exception {
    var created = send("", "{\"url\":\"https://shop.invalid/hooks\"}");
    assertThat(created.getStatus()).isEqualTo(201);

    String id = JsonPath.read(created.getContentAsString(), "$.endpointId");
    var verified = send("/" + id + "/verify", "");

    assertThat(verified.getStatus()).isEqualTo(422);
    assertThat(verified.getContentAsString()).contains("HOST_NOT_ALLOWED");
  }

  private MockHttpServletResponse send(String path, String body) throws Exception {
    return mvc.perform(
            post("/api/v1/webhook-endpoints" + path)
                .header("Authorization", "ApiKey " + merchant.apiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andReturn()
        .getResponse();
  }
}
