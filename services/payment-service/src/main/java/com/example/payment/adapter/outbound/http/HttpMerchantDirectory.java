package com.example.payment.adapter.outbound.http;

import com.example.payment.application.MerchantDirectory;
import com.example.payment.application.MerchantProfile;
import com.example.payment.config.MerchantDirectoryProperties;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.CurrencyCode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Asks Merchant Service who owns an API key.
 *
 * <p>Successful answers are cached briefly, because the key check is deliberately slow and runs on
 * every request. Invalid keys and failures are never cached. When Merchant Service cannot answer,
 * the request is refused rather than let through on old data.
 */
@Component
class HttpMerchantDirectory implements MerchantDirectory {

  record VerifyResponse(boolean valid, VerifiedMerchant merchant) {}

  record VerifiedMerchant(
      UUID id,
      String status,
      CurrencyCode currency,
      long perTransactionLimitMinor,
      long dailyLimitMinor) {}

  private final RestClient http;
  private final Cache<String, MerchantProfile> cache;

  HttpMerchantDirectory(RestClient.Builder builder, MerchantDirectoryProperties properties) {
    var requests =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build());
    requests.setReadTimeout(properties.readTimeout());
    this.http =
        builder
            .requestFactory(requests)
            .baseUrl(properties.baseUrl())
            .defaultHeaders(h -> h.setBasicAuth(properties.username(), properties.password()))
            .build();
    this.cache =
        Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(properties.cacheTtl()).build();
  }

  @Override
  public Optional<MerchantProfile> authenticate(String apiKey) {
    // Keyed by hash so that raw keys do not sit in memory. A null from the loader is not cached.
    return Optional.ofNullable(cache.get(sha256(apiKey), ignored -> verify(apiKey)));
  }

  private MerchantProfile verify(String apiKey) {
    VerifyResponse response;
    try {
      response =
          http.post()
              .uri("/internal/v1/credentials/verify")
              .contentType(MediaType.APPLICATION_JSON)
              .header(CorrelationId.HEADER, CorrelationId.current())
              .body(Map.of("apiKey", apiKey))
              .retrieve()
              .body(VerifyResponse.class);
    } catch (RestClientException e) {
      throw new UnavailableException("Merchant Service could not verify a credential", e);
    }
    if (response == null || (response.valid() && response.merchant() == null)) {
      throw new UnavailableException(
          "Merchant Service returned an unusable answer",
          new IllegalStateException("The merchant is missing"));
    }
    if (!response.valid()) {
      return null;
    }
    VerifiedMerchant m = response.merchant();
    return new MerchantProfile(
        m.id(),
        "ACTIVE".equals(m.status()), // Any status added later counts as inactive.
        m.currency(),
        m.perTransactionLimitMinor(),
        m.dailyLimitMinor());
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every JDK provides SHA-256", e);
    }
  }
}
