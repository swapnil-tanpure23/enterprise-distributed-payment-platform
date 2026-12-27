package com.example.platform.merchant;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** Import this into a service whose callers authenticate with merchant API keys. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MerchantDirectoryProperties.class)
public class MerchantAuthConfiguration {

  @Bean
  MerchantDirectory merchantDirectory(
      RestClient.Builder builder, MerchantDirectoryProperties properties) {
    return new HttpMerchantDirectory(builder, properties);
  }
}
