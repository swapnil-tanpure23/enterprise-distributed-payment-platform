package com.example.notification.application;

import com.example.notification.domain.port.Endpoints.Secrets;
import com.example.notification.domain.port.SecretVault;
import com.example.platform.kernel.PublicId;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Signs webhooks as the Standard Webhooks specification describes, so that merchants can check them
 * with existing libraries. The signature covers the time of sending, which lets a receiver refuse
 * old messages that someone recorded.
 */
@Component
public class WebhookSigner {

  private static final String SECRET_PREFIX = "whsec_";
  private static final SecureRandom RANDOM = new SecureRandom();

  private final SecretVault vault;
  private final Clock clock;

  WebhookSigner(SecretVault vault, Clock clock) {
    this.vault = vault;
    this.clock = clock;
  }

  static byte[] newSecret() {
    byte[] secret = new byte[32];
    RANDOM.nextBytes(secret);
    return secret;
  }

  /** The form in which merchants get a secret. */
  static String display(byte[] secret) {
    return SECRET_PREFIX + Base64.getEncoder().encodeToString(secret);
  }

  /**
   * The headers for one attempt. The ID stays the same in every attempt and replay, so receivers
   * can use it to ignore repeats. Right after a rotation there are two signatures.
   */
  Map<String, String> headers(UUID endpointId, UUID eventId, Secrets secrets, String body) {
    String id = PublicId.EVENT.encode(eventId);
    long timestamp = clock.instant().getEpochSecond();
    String signature = sign(vault.decrypt(endpointId, secrets.current()), id, timestamp, body);
    if (secrets.previous() != null) {
      signature += " " + sign(vault.decrypt(endpointId, secrets.previous()), id, timestamp, body);
    }
    return Map.of(
        "webhook-id", id,
        "webhook-timestamp", Long.toString(timestamp),
        "webhook-signature", signature);
  }

  static String sign(byte[] secret, String id, long timestamp, String body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      byte[] signed = (id + "." + timestamp + "." + body).getBytes(StandardCharsets.UTF_8);
      return "v1," + Base64.getEncoder().encodeToString(mac.doFinal(signed));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Every JDK provides HmacSHA256", e);
    }
  }
}
