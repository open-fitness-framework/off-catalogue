package org.openfitnessframework.off.catalogue.fetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FetchPolicyTest {

  @Test
  void parsesTheAllowlist() {
    assertThat(FetchPolicy.parseAllowedHosts(" Gateway, ,10.0.0.5,[::1] "))
        .containsExactly("gateway", "10.0.0.5", "::1");
    assertThat(FetchPolicy.parseAllowedHosts(null)).isEmpty();
    assertThatThrownBy(() -> FetchPolicy.parseAllowedHosts("http://gateway"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void checksUrls() throws Exception {
    FetchPolicy policy = new FetchPolicy(Set.of("gateway", "::1"), 10, Duration.ofSeconds(1));
    assertThat(policy.check("HTTP://Gateway:8080/a%20b?q=1#f", true))
        .hasToString("http://Gateway:8080/a%20b?q=1");
    assertThat(policy.check("https://example.org", false)).hasToString("https://example.org/");
    assertThat(policy.check("http://[::1]:9/x", true)).hasToString("http://[::1]:9/x");
    assertThat(policy.isAllowed("[::1]")).isTrue();
    assertThatThrownBy(() -> policy.check("not a url", false)).hasMessage("not a valid URL");
    assertThatThrownBy(() -> policy.check("mailto:a@b", false)).hasMessage("not an absolute URL");
    assertThatThrownBy(() -> policy.check("http://other/x", true))
        .hasMessage("plain http for a host that is not on the allowlist");
  }

  @Test
  void validatesLimits() {
    assertThatThrownBy(() -> new FetchPolicy(Set.of(), 0, Duration.ofSeconds(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new FetchPolicy(Set.of(), 1, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void describesUrlsWithoutQuery() {
    assertThat(FetchPolicy.describe(URI.create("https://h:8443/p/jwks?token=x")))
        .isEqualTo("https://h/p/jwks");
    assertThat(FetchPolicy.describe(URI.create("https://h"))).isEqualTo("https://h/");
  }

  @Test
  void blocksPrivateAndSpecialAddresses() throws Exception {
    for (String blocked :
        new String[] {
          "127.0.0.1",
          "10.0.0.1",
          "172.16.0.1",
          "192.168.0.1",
          "169.254.169.254",
          "0.0.0.0",
          "0.1.2.3",
          "100.64.0.1",
          "224.0.0.1",
          "255.255.255.255",
          "::1",
          "::",
          "fe80::1",
          "fc00::1",
          "fd12::1",
          "fec0::1",
          "ff02::1",
          "::ffff:127.0.0.1"
        }) {
      assertThat(AddressRules.isBlocked(InetAddress.getAllByName(blocked)[0])).as(blocked).isTrue();
    }
    for (String allowed : new String[] {"93.184.215.14", "100.128.0.1", "2001:db8::1", "8.8.8.8"}) {
      assertThat(AddressRules.isBlocked(InetAddress.getAllByName(allowed)[0]))
          .as(allowed)
          .isFalse();
    }
  }
}
