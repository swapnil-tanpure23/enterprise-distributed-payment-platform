package com.example.notification.adapter.outbound.http;

import com.example.notification.domain.policy.PublicAddresses;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.stream.Stream;
import org.apache.hc.client5.http.DnsResolver;

/**
 * Refuses hosts that lead to anything but public addresses. The connection is made to exactly the
 * addresses returned here, so a DNS answer that changes after the check gains nothing.
 */
class GuardedDnsResolver implements DnsResolver {

  static class HostNotAllowedException extends UnknownHostException {
    private static final long serialVersionUID = 1L;

    HostNotAllowedException(String host) {
      super(host);
    }
  }

  /** Each may take a whole connect timeout, so a host with hundreds of dead ones must not help. */
  private static final int MOST_TRIED = 3;

  private final DnsResolver delegate;

  GuardedDnsResolver(DnsResolver delegate) {
    this.delegate = delegate;
  }

  /** One bad address is enough to refuse all of them. */
  @Override
  public InetAddress[] resolve(String host) throws UnknownHostException {
    InetAddress[] addresses = delegate.resolve(host);
    if (addresses == null
        || addresses.length == 0
        || !Stream.of(addresses).allMatch(PublicAddresses::contains)) {
      throw new HostNotAllowedException(host);
    }
    return Arrays.copyOf(addresses, Math.min(addresses.length, MOST_TRIED));
  }

  @Override
  public String resolveCanonicalHostname(String host) {
    return host;
  }
}
