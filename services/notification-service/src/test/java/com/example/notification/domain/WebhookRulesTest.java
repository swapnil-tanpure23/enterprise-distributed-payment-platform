package com.example.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.notification.domain.exception.NotificationException;
import com.example.notification.domain.policy.Backoff;
import com.example.notification.domain.policy.PublicAddresses;
import com.example.notification.domain.policy.WebhookUrl;
import java.net.InetAddress;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookRulesTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://shop.example/hooks",
        "https://SHOP.example.com:443/hooks?source=payments",
        "https://a-b.xn--p1ai/"
      })
  void acceptsPublicHttpsUrls(String url) {
    assertThat(WebhookUrl.check(url, false)).hasToString(url);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://shop.example/hooks",
        "https://shop.example:8443/hooks",
        "https://user:password@shop.example/hooks",
        "https://shop.example@127.0.0.1/",
        "https://shop.example/hooks#fragment",
        "https://localhost/hooks",
        "https://intranet/hooks",
        "https://127.0.0.1/hooks",
        "https://2130706433/hooks",
        "https://0x7f.0x1/hooks",
        "https://0177.0.0.1/hooks",
        "https://[::1]/hooks",
        "https://[::ffff:127.0.0.1]/hooks",
        "https://shop.example./hooks",
        "https:///hooks",
        "https:shop.example",
        "ftp://shop.example/hooks",
        "file:///etc/passwd",
        "/hooks",
        "not a url"
      })
  void refusesEverythingElse(String url) {
    assertThatThrownBy(() -> WebhookUrl.check(url, false))
        .isInstanceOfSatisfying(
            NotificationException.class,
            e -> assertThat(e.reason()).isEqualTo(NotificationException.Reason.URL_NOT_ALLOWED));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "0.0.0.0",
        "10.1.2.3",
        "100.64.0.1",
        "100.127.255.255",
        "127.0.0.1",
        "169.254.169.254", // Cloud metadata
        "172.16.0.1",
        "172.31.255.255",
        "192.0.0.1",
        "192.168.1.1",
        "198.18.0.1",
        "198.19.255.255",
        "224.0.0.1",
        "255.255.255.255",
        "::",
        "::1",
        "::ffff:10.0.0.1",
        "64:ff9b::a00:1", // An IPv4 address behind NAT64
        "fc00::1",
        "fd00:ec2::254", // Cloud metadata
        "fe80::1",
        "ff02::1",
        "2001:db8::1",
        "2001::1", // Teredo
        "2002:a00:1::1", // 6to4 of 10.0.0.1
        "3fff::1"
      })
  void privateAndSpecialAddressesAreNotPublic(String address) throws Exception {
    assertThat(PublicAddresses.contains(InetAddress.getByName(address))).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1.1.1.1",
        "9.255.255.255",
        "11.0.0.0",
        "100.63.255.255",
        "100.128.0.0",
        "172.15.255.255",
        "172.32.0.0",
        "192.167.255.255",
        "198.17.255.255",
        "198.20.0.0",
        "223.255.255.255",
        "2606:4700::1111",
        "2001:4860::8888"
      })
  void neighbouringAddressesArePublic(String address) throws Exception {
    assertThat(PublicAddresses.contains(InetAddress.getByName(address))).isTrue();
  }

  @Test
  void waitsTwiceAsLongAfterEachFailureUpToAMaximum() {
    var backoff = new Backoff(Duration.ofSeconds(5), Duration.ofHours(6));

    assertThat(backoff.after(1, 1)).isEqualTo(Duration.ofSeconds(5));
    assertThat(backoff.after(2, 1)).isEqualTo(Duration.ofSeconds(10));
    assertThat(backoff.after(5, 1)).isEqualTo(Duration.ofSeconds(80));
    assertThat(backoff.after(5, 0)).as("jitter takes off up to half").hasSeconds(40);
    assertThat(backoff.after(16, 1)).isEqualTo(Duration.ofHours(6));
    assertThat(backoff.after(10_000, 1)).isEqualTo(Duration.ofHours(6));
  }
}
