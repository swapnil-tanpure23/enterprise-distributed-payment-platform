package com.example.merchant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.platform.kernel.PublicId;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest(properties = {"management.server.port=", "LOG_FORMAT="})
@AutoConfigureMockMvc
class MerchantApiTest {

  private static final String PASSWORD = "test-only-password";
  private static final RequestPostProcessor ADMIN = httpBasic("platform-admin", PASSWORD);
  private static final RequestPostProcessor OPS = httpBasic("ops-analyst", PASSWORD);
  private static final RequestPostProcessor SERVICE = httpBasic("payment-service", PASSWORD);
  private static final OpenApiContract CONTRACT = OpenApiContract.load("merchant-service.v1.yaml");

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "merchant_test");
    registry.add("PLATFORM_ADMIN_PASSWORD", () -> PASSWORD);
    registry.add("OPS_ANALYST_PASSWORD", () -> PASSWORD);
    registry.add("PAYMENT_SERVICE_PASSWORD", () -> PASSWORD);
    registry.add("NOTIFICATION_SERVICE_PASSWORD", () -> PASSWORD);
  }

  @Test
  void registersAndReadsAMerchant() throws Exception {
    var created = send(post("/api/v1/merchants"), ADMIN, registration(reference(), 1_000, 5_000));

    assertThat(created.getStatus()).isEqualTo(201);
    CONTRACT.assertMatches("Merchant", created.getContentAsString());
    var read = send(get(created.getHeader("Location")), OPS, null);
    assertThat(read.getContentAsString()).isEqualTo(created.getContentAsString());
  }

  @Test
  void notificationServiceMayVerifyKeysToo() throws Exception {
    var verified =
        send(
            post("/internal/v1/credentials/verify"),
            httpBasic("notification-service", PASSWORD),
            "{\"apiKey\":\"x\"}");

    assertThat(verified.getStatus()).isEqualTo(200);
  }

  @Test
  void externalReferenceIsUnique() throws Exception {
    String body = registration(reference(), 1_000, 5_000);
    send(post("/api/v1/merchants"), ADMIN, body);

    assertProblem(
        send(post("/api/v1/merchants"), ADMIN, body), 409, "DUPLICATE_EXTERNAL_REFERENCE");
  }

  @Test
  void rejectsInvalidRegistrations() throws Exception {
    assertProblem(
        send(post("/api/v1/merchants"), ADMIN, registration(reference(), 5_000, 1_000)),
        422,
        "INVALID_LIMITS");
    assertProblem(
        send(post("/api/v1/merchants"), ADMIN, registration("has spaces", 1, 1)),
        400,
        "VALIDATION_FAILED");
    assertProblem(send(post("/api/v1/merchants"), ADMIN, "{"), 400, "MALFORMED_REQUEST");
  }

  @Test
  void enforcesRoles() throws Exception {
    String merchant = register();
    String body = registration(reference(), 1, 1);

    assertProblem(send(post("/api/v1/merchants"), null, body), 401, "UNAUTHENTICATED");
    assertProblem(send(post("/api/v1/merchants"), OPS, body), 403, "ACCESS_DENIED");
    assertProblem(send(get("/api/v1/merchants/" + merchant), SERVICE, null), 403, "ACCESS_DENIED");
    assertProblem(
        send(post("/internal/v1/credentials/verify"), ADMIN, "{\"apiKey\":\"x\"}"),
        403,
        "ACCESS_DENIED");
  }

  @Test
  void apiKeyIsShownOnceAndStoredOnlyAsAHash() throws Exception {
    String merchant = register();
    var issued = send(post(credentials(merchant)), ADMIN, null);
    CONTRACT.assertMatches("IssuedCredential", issued.getContentAsString());
    String secret = apiKey(issued).split("\\.")[1];

    var listed = send(get(credentials(merchant)), ADMIN, null);
    CONTRACT.assertMatches("CredentialList", listed.getContentAsString());
    assertThat(listed.getContentAsString()).doesNotContain(secret);

    List<String> hashes =
        jdbc.sql("SELECT secret_hash FROM merchant_credentials").query(String.class).list();
    assertThat(hashes).isNotEmpty().allMatch(h -> h.startsWith("$2a$")).noneMatch(secret::equals);
  }

  @Test
  void verifiesOnlyTheExactKey() throws Exception {
    String merchant = register();
    String key = apiKey(send(post(credentials(merchant)), ADMIN, null));

    var verified = verify(key);
    CONTRACT.assertMatches("VerifyResponse", verified.getContentAsString());
    assertThat(this.<Boolean>read(verified, "$.valid")).isTrue();
    assertThat(this.<String>read(verified, "$.merchant.id"))
        .isEqualTo(PublicId.MERCHANT.decode(merchant).orElseThrow().toString());

    char last = key.charAt(key.length() - 2);
    String altered =
        key.substring(0, key.length() - 2)
            + (last == 'A' ? 'B' : 'A')
            + key.charAt(key.length() - 1);
    assertInvalid(altered);
    assertInvalid("ppk_000000000000." + key.split("\\.")[1]);
    assertInvalid("no-separator");
  }

  @Test
  void revokedKeyStopsWorking() throws Exception {
    String merchant = register();
    var issued = send(post(credentials(merchant)), ADMIN, null);
    String url = credentials(merchant) + "/" + read(issued, "$.credentialId");

    assertThat(send(delete(url), ADMIN, null).getStatus()).isEqualTo(204);

    assertInvalid(apiKey(issued));
    assertProblem(
        send(post(url + "/rotate"), ADMIN, "{\"gracePeriodSeconds\":60}"),
        409,
        "CREDENTIAL_NOT_ACTIVE");
  }

  @Test
  void rotationHonoursTheGracePeriod() throws Exception {
    String merchant = register();
    var first = send(post(credentials(merchant)), ADMIN, null);
    var second = rotate(merchant, first, 3_600);
    assertValid(apiKey(first));
    assertValid(apiKey(second));

    var third = rotate(merchant, second, 0);
    assertInvalid(apiKey(second));
    assertValid(apiKey(third));
  }

  @Test
  void anotherMerchantsCredentialCannotBeRevoked() throws Exception {
    String owner = register();
    var issued = send(post(credentials(owner)), ADMIN, null);

    var response =
        send(delete(credentials(register()) + "/" + read(issued, "$.credentialId")), ADMIN, null);

    assertProblem(response, 404, "CREDENTIAL_NOT_FOUND");
    assertValid(apiKey(issued));
  }

  @Test
  void privilegedChangesAreAuditedAndTheAuditLogIsAppendOnly() throws Exception {
    String merchant = register();
    send(put("/api/v1/merchants/" + merchant + "/status"), ADMIN, "{\"status\":\"SUSPENDED\"}");
    send(
        put("/api/v1/merchants/" + merchant + "/limits"),
        ADMIN,
        "{\"perTransactionLimitMinor\":7,\"dailyLimitMinor\":9}");

    List<String> actions =
        jdbc.sql(
                """
                SELECT action || ' by ' || actor || ' ' || correlation_id FROM audit_log
                WHERE target_id = :id ORDER BY occurred_at
                """)
            .param("id", PublicId.MERCHANT.decode(merchant).orElseThrow())
            .query(String.class)
            .list();
    assertThat(actions)
        .containsExactly(
            "MERCHANT_REGISTERED by platform-admin test-correlation",
            "MERCHANT_STATUS_CHANGED by platform-admin test-correlation",
            "MERCHANT_LIMITS_CHANGED by platform-admin test-correlation");
    assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log").update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET actor = 'x'").update())
        .hasMessageContaining("append-only");
  }

  private String register() throws Exception {
    return read(
        send(post("/api/v1/merchants"), ADMIN, registration(reference(), 1_000, 5_000)),
        "$.merchantId");
  }

  private MockHttpServletResponse rotate(
      String merchant, MockHttpServletResponse issued, int graceSeconds) throws Exception {
    return send(
        post(credentials(merchant) + "/" + read(issued, "$.credentialId") + "/rotate"),
        ADMIN,
        "{\"gracePeriodSeconds\":" + graceSeconds + "}");
  }

  private MockHttpServletResponse verify(String key) throws Exception {
    return send(post("/internal/v1/credentials/verify"), SERVICE, "{\"apiKey\":\"" + key + "\"}");
  }

  private void assertValid(String key) throws Exception {
    assertThat(this.<Boolean>read(verify(key), "$.valid")).isTrue();
  }

  private void assertInvalid(String key) throws Exception {
    var response = verify(key);
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo("{\"valid\":false}");
  }

  private MockHttpServletResponse send(
      MockHttpServletRequestBuilder request, RequestPostProcessor identity, String body)
      throws Exception {
    request.header("X-Correlation-Id", "test-correlation");
    if (identity != null) {
      request.with(identity);
    }
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return mvc.perform(request).andReturn().getResponse();
  }

  private static void assertProblem(MockHttpServletResponse response, int status, String code)
      throws Exception {
    String body = response.getContentAsString();
    assertThat(response.getStatus()).as(body).isEqualTo(status);
    assertThat(response.getContentType()).startsWith("application/problem+json");
    CONTRACT.assertMatches("Problem", body);
    assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo(code);
  }

  private <T> T read(MockHttpServletResponse response, String path) throws Exception {
    return JsonPath.read(response.getContentAsString(), path);
  }

  private String apiKey(MockHttpServletResponse issued) throws Exception {
    return read(issued, "$.apiKey");
  }

  private static String credentials(String merchant) {
    return "/api/v1/merchants/" + merchant + "/credentials";
  }

  private static String reference() {
    return "M-" + UUID.randomUUID();
  }

  private static String registration(String reference, long perTransaction, long daily) {
    return """
        {"externalReference":"%s","legalName":"Test Ltd","displayName":"Test",
         "defaultCurrency":"INR","perTransactionLimitMinor":%d,"dailyLimitMinor":%d}
        """
        .formatted(reference, perTransaction, daily);
  }
}
