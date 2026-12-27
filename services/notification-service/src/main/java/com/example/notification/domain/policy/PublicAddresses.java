package com.example.notification.domain.policy;

import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.stream.Stream;

/**
 * Tells public internet addresses from all others. Merchants choose where we connect to, and must
 * not be able to choose something inside our own network, such as a database or the cloud metadata
 * service.
 */
public final class PublicAddresses {

  private record Block(byte[] network, int prefix) {

    static Block of(String text) {
      String[] parts = text.split("/");
      try { // Literal addresses are parsed without a DNS lookup.
        return new Block(InetAddress.getByName(parts[0]).getAddress(), Integer.parseInt(parts[1]));
      } catch (UnknownHostException e) {
        throw new IllegalArgumentException(text, e);
      }
    }

    boolean contains(byte[] address) {
      if (address.length != network.length) {
        return false;
      }
      int rest = address.length * 8 - prefix;
      return new BigInteger(1, address)
          .shiftRight(rest)
          .equals(new BigInteger(1, network).shiftRight(rest));
    }
  }

  /** Special purposes according to IANA's IPv4 registry, multicast and reserved space. */
  private static final List<Block> BLOCKED_IPV4 =
      blocks(
          "0.0.0.0/8",
          "10.0.0.0/8",
          "100.64.0.0/10",
          "127.0.0.0/8",
          "169.254.0.0/16",
          "172.16.0.0/12",
          "192.0.0.0/24",
          "192.0.2.0/24",
          "192.88.99.0/24",
          "192.168.0.0/16",
          "198.18.0.0/15",
          "198.51.100.0/24",
          "203.0.113.0/24",
          "224.0.0.0/4",
          "240.0.0.0/4");

  /** All public IPv6 addresses assigned so far. Everything else is refused. */
  private static final Block PUBLIC_IPV6 = Block.of("2000::/3");

  /** Within that: protocol assignments and Teredo, documentation, and 6to4, which wraps IPv4. */
  private static final List<Block> BLOCKED_IPV6 =
      blocks("2001::/23", "2001:db8::/32", "2002::/16", "3fff::/20");

  private PublicAddresses() {}

  public static boolean contains(InetAddress address) {
    byte[] bytes = address.getAddress();
    return address instanceof Inet4Address
        ? BLOCKED_IPV4.stream().noneMatch(b -> b.contains(bytes))
        : PUBLIC_IPV6.contains(bytes) && BLOCKED_IPV6.stream().noneMatch(b -> b.contains(bytes));
  }

  private static List<Block> blocks(String... texts) {
    return Stream.of(texts).map(Block::of).toList();
  }
}
