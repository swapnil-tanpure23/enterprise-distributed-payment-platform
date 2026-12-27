package com.example.notification.adapter.outbound.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.notification.TestProperties;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AesSecretVaultTest {

  private final AesSecretVault vault = new AesSecretVault(TestProperties.withKey(new byte[32]));
  private final UUID endpoint = UUID.randomUUID();
  private final byte[] secret = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};

  @Test
  void decryptsWhatItEncrypted() {
    byte[] stored = vault.encrypt(endpoint, secret);

    assertThat(vault.decrypt(endpoint, stored)).isEqualTo(secret);
    assertThat(stored).isNotEqualTo(vault.encrypt(endpoint, secret));
  }

  @Test
  void refusesASecretThatWasChangedMovedOrEncryptedWithAnotherKey() {
    byte[] stored = vault.encrypt(endpoint, secret);
    byte[] changed = stored.clone();
    changed[changed.length - 1] ^= 1;
    byte[] otherKey = new byte[32];
    otherKey[0] = 1;

    assertThatThrownBy(() -> vault.decrypt(endpoint, changed))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> vault.decrypt(UUID.randomUUID(), stored))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> new AesSecretVault(TestProperties.withKey(otherKey)).decrypt(endpoint, stored))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void refusesToStartWithAWeakKey() {
    assertThatThrownBy(() -> new AesSecretVault(TestProperties.withKey(new byte[16])))
        .hasMessageContaining("32 bytes")
        .hasMessageNotContaining(Base64.getEncoder().encodeToString(new byte[16]));
  }
}
