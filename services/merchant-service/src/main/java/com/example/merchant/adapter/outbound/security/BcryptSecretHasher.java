package com.example.merchant.adapter.outbound.security;

import com.example.merchant.domain.port.SecretHasher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
class BcryptSecretHasher implements SecretHasher {

  private final PasswordEncoder encoder;

  BcryptSecretHasher(PasswordEncoder encoder) {
    this.encoder = encoder;
  }

  @Override
  public String hash(String secret) {
    return encoder.encode(secret);
  }

  @Override
  public boolean matches(String secret, String hash) {
    return encoder.matches(secret, hash);
  }
}
