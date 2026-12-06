package org.openfitnessframework.off.catalogue.fetch;

import java.net.InetAddress;

/** Which resolved addresses a fetch must not connect to unless the host is on the allowlist. */
public final class AddressRules {

  private AddressRules() {}

  /**
   * Whether an address is refused for hosts that are not on the allowlist: loopback, private (RFC
   * 1918, shared address space RFC 6598), link-local, unique-local ({@code fc00::/7}), unspecified
   * ({@code 0.0.0.0/8}, {@code ::}), multicast and broadcast.
   *
   * @param address a resolved address
   * @return true if it is refused
   */
  public static boolean isBlocked(InetAddress address) {
    if (address.isAnyLocalAddress()
        || address.isLoopbackAddress()
        || address.isLinkLocalAddress()
        || address.isSiteLocalAddress()
        || address.isMulticastAddress()) {
      return true;
    }
    byte[] b = address.getAddress();
    if (b.length == 4) {
      int first = b[0] & 0xff;
      int second = b[1] & 0xff;
      boolean broadcast =
          first == 255 && second == 255 && (b[2] & 0xff) == 255 && (b[3] & 0xff) == 255;
      return first == 0 || (first == 100 && (second & 0xc0) == 64) || broadcast;
    }
    // IPv6 unique-local fc00::/7 (site-local fec0::/10 is covered above)
    return (b[0] & 0xfe) == 0xfc;
  }
}
