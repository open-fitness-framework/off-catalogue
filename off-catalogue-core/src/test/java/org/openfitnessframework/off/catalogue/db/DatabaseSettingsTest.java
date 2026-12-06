package org.openfitnessframework.off.catalogue.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DatabaseSettingsTest {

  @Test
  void neverPrintsThePassword() {
    DatabaseSettings settings =
        new DatabaseSettings("jdbc:postgresql://db:5432/ofc", "ofc", "test-only-password");
    assertThat(settings.toString())
        .contains("jdbc:postgresql://db:5432/ofc", "ofc")
        .doesNotContain("test-only-password");
  }

  @Test
  void acceptsMissingUserAndPassword() {
    DatabaseSettings settings = new DatabaseSettings("jdbc:postgresql://db/ofc", null, null);
    assertThat(settings.user()).isNull();
    assertThat(settings.password()).isNull();
  }

  @Test
  void rejectsOtherDatabases() {
    assertThatThrownBy(() -> new DatabaseSettings("jdbc:mysql://db/ofc", null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("jdbc:postgresql:");
  }
}
