package com.example.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class WebhookSignerTest {

  /** The example published with the Standard Webhooks specification. */
  @Test
  void signsLikeTheSpecification() {
    byte[] secret = Base64.getDecoder().decode("MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw");

    String signature =
        WebhookSigner.sign(
            secret, "msg_p5jXN8AQM9LWM0D4loKWxJek", 1614265330, "{\"test\": 2432232314}");

    assertThat(signature).isEqualTo("v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=");
  }

  @Test
  void secretsAreRandomAndShownInTheUsualForm() {
    byte[] secret = WebhookSigner.newSecret();

    assertThat(secret).hasSize(32).isNotEqualTo(WebhookSigner.newSecret());
    assertThat(WebhookSigner.display(secret))
        .isEqualTo("whsec_" + Base64.getEncoder().encodeToString(secret));
  }
}
