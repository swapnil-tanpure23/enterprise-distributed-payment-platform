package com.example.notification.domain.port;

import java.util.UUID;

/** Encrypts signing secrets for storage. */
public interface SecretVault {

  /** The result can only be decrypted for the same endpoint. */
  byte[] encrypt(UUID endpointId, byte[] secret);

  byte[] decrypt(UUID endpointId, byte[] encrypted);
}
