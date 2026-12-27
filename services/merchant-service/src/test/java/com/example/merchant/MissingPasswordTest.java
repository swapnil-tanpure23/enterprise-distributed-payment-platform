package com.example.merchant;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;

class MissingPasswordTest {

  @Test
  void serviceDoesNotStartWithoutAllItsPasswords() {
    var application = new SpringApplicationBuilder(MerchantApplication.class);

    assertThatThrownBy(
            () ->
                application.run(
                    "--MERCHANT_DB_URL=jdbc:postgresql://localhost:1/none",
                    "--MERCHANT_DB_USERNAME=none",
                    "--MERCHANT_DB_PASSWORD=test-only-password",
                    "--PLATFORM_ADMIN_PASSWORD=test-only-password",
                    "--OPS_ANALYST_PASSWORD=test-only-password",
                    "--PAYMENT_SERVICE_PASSWORD=test-only-password"))
        .hasMessageEndingWith("set their variables: [app.identities[3].password]");
  }
}
