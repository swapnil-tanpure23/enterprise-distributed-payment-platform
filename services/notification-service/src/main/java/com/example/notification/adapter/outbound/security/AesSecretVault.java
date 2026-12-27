package com.example.notification.adapter.outbound.security;

import com.example.notification.application.WebhookProperties;
import com.example.notification.domain.port.SecretVault;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM. The stored form is a format number, the nonce, and the ciphertext. The endpoint ID
 * is authenticated with it, so a secret copied to another endpoint's row is useless there.
 */
@Component
class AesSecretVault implements SecretVault {

  /** Allows for another key or algorithm later. */
  private static final byte FORMAT = 1;

  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final SecretKeySpec key;

  AesSecretVault(WebhookProperties properties) {
    this.key = new SecretKeySpec(decode(properties.secretsKey()), "AES");
  }

  /** The error must not quote the key. */
  private static byte[] decode(String text) {
    byte[] key;
    try {
      key = Base64.getDecoder().decode(text);
    } catch (IllegalArgumentException e) {
      key = new byte[0];
    }
    if (key.length != 32) {
      throw new IllegalArgumentException("app.webhooks.secrets-key must be 32 bytes in base64");
    }
    return key;
  }

  @Override
  public byte[] encrypt(UUID endpointId, byte[] secret) {
    byte[] nonce = new byte[NONCE_BYTES];
    RANDOM.nextBytes(nonce);
    byte[] encrypted = run(Cipher.ENCRYPT_MODE, endpointId, nonce, secret);
    return ByteBuffer.allocate(1 + NONCE_BYTES + encrypted.length)
        .put(FORMAT)
        .put(nonce)
        .put(encrypted)
        .array();
  }

  @Override
  public byte[] decrypt(UUID endpointId, byte[] stored) {
    ByteBuffer buffer = ByteBuffer.wrap(stored);
    if (buffer.get() != FORMAT) {
      throw new IllegalStateException("Unknown format of a stored secret");
    }
    byte[] nonce = new byte[NONCE_BYTES];
    buffer.get(nonce);
    byte[] encrypted = new byte[buffer.remaining()];
    buffer.get(encrypted);
    return run(Cipher.DECRYPT_MODE, endpointId, nonce, encrypted);
  }

  private byte[] run(int mode, UUID endpointId, byte[] nonce, byte[] input) {
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(
          ByteBuffer.allocate(16)
              .putLong(endpointId.getMostSignificantBits())
              .putLong(endpointId.getLeastSignificantBits())
              .array());
      return cipher.doFinal(input);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Cannot process the secret of endpoint " + endpointId, e);
    }
  }
}
