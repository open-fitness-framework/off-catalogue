package org.openfitnessframework.off.catalogue.server.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The operator settings (PROJ-15 AC-20). */
class OperatorSettingsTest {

  @Test
  void blankValuesAreUnsetAndOthersAreTrimmed() {
    OperatorSettings settings = OperatorSettings.of(" Lab ", "", "  ", null, "https://p.example/");
    assertThat(settings.name()).isEqualTo("Lab");
    assertThat(settings.url()).isNull();
    assertThat(settings.email()).isNull();
    assertThat(settings.mailto()).isNull();
    assertThat(settings.privacyUrl()).isEqualTo("https://p.example/");
    assertThat(settings.any()).isTrue();
    assertThat(OperatorSettings.none().any()).isFalse();
    assertThat(OperatorSettings.of(null, null, "a@b.example", null, null).mailto())
        .isEqualTo("mailto:a@b.example");
  }

  @Test
  void theNameHasAtMost200CharactersWithoutControlCharacters() {
    assertThat(OperatorSettings.isValidName("x".repeat(200))).isTrue();
    assertThat(OperatorSettings.isValidName("ü".repeat(200))).isTrue();
    assertThat(OperatorSettings.isValidName("x".repeat(201))).isFalse();
    assertThat(OperatorSettings.isValidName("")).isFalse();
    assertThat(OperatorSettings.isValidName("a\nb")).isFalse();
    assertThat(OperatorSettings.isValidName("a\u0000b")).isFalse();
    assertThatThrownBy(() -> OperatorSettings.of("x".repeat(201), null, null, null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Invalid OFC_OPERATOR_NAME");
  }

  @Test
  void urlsAreAbsoluteHttpOrHttps() {
    assertThat(OperatorSettings.isValidUrl("https://lab.example/")).isTrue();
    assertThat(OperatorSettings.isValidUrl("http://lab.example/a?b=c")).isTrue();
    assertThat(OperatorSettings.isValidUrl("ftp://lab.example/")).isFalse();
    assertThat(OperatorSettings.isValidUrl("javascript:alert(1)")).isFalse();
    assertThat(OperatorSettings.isValidUrl("/relative")).isFalse();
    assertThat(OperatorSettings.isValidUrl("https://")).isFalse();
    assertThat(OperatorSettings.isValidUrl("https://lab.example/a b")).isFalse();
    assertThat(OperatorSettings.isValidUrl("https://lab.example/" + "a".repeat(2100))).isFalse();
    assertThatThrownBy(() -> OperatorSettings.of(null, "lab.example", null, null, null))
        .hasMessageStartingWith("Invalid OFC_OPERATOR_URL");
    assertThatThrownBy(() -> OperatorSettings.of(null, null, null, "mailto:x@y.z", null))
        .hasMessageStartingWith("Invalid OFC_LEGAL_NOTICE_URL");
    assertThatThrownBy(() -> OperatorSettings.of(null, null, null, null, "x"))
        .hasMessageStartingWith("Invalid OFC_PRIVACY_URL");
  }

  @Test
  void theEmailIsAPlainAddress() {
    assertThat(OperatorSettings.isValidEmail("contact@lab.example")).isTrue();
    assertThat(OperatorSettings.isValidEmail("a.b+c@sub.lab.example")).isTrue();
    assertThat(OperatorSettings.isValidEmail("contact@localhost")).isFalse();
    assertThat(OperatorSettings.isValidEmail("contact")).isFalse();
    assertThat(OperatorSettings.isValidEmail("a b@lab.example")).isFalse();
    assertThat(OperatorSettings.isValidEmail("a@lab.example?subject=x")).isFalse();
    assertThatThrownBy(() -> OperatorSettings.of(null, null, "nope", null, null))
        .hasMessageStartingWith("Invalid OFC_CONTACT_EMAIL");
  }
}
