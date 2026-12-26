package com.example.processor.adapter.outbound.provider;

import com.example.processor.config.ProviderProperties;
import com.example.processor.domain.port.PaymentProvider;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.springframework.web.client.RestClient;

/** Opens the package-private adapter to tests. */
public final class SimulatorProviderFactory {

  private SimulatorProviderFactory() {}

  public static PaymentProvider create(String baseUrl) {
    var second = Duration.ofSeconds(1);
    return new SimulatorProvider(
        RestClient.builder(),
        new ProviderProperties(baseUrl, second, second),
        new SimpleMeterRegistry());
  }
}
