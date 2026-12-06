package org.openfitnessframework.off.catalogue.server.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.catalogue.store.ArtifactType;

/** PROJ-16 AC-9 to AC-11, AC-14 and EC-11: limits and allowlists. */
class UploadSettingsTest {

  @Test
  void theDefaultsMatchTheSpec() {
    UploadSettings defaults = UploadSettings.defaults();
    assertThat(defaults.mediaTypes().get(ArtifactType.EVIDENCE))
        .containsExactlyInAnyOrder(
            "application/json",
            "application/ld+json",
            "application/geo+json",
            "text/csv",
            "text/plain",
            "application/xml",
            "application/pdf",
            "application/zip",
            "application/gzip",
            "image/png",
            "image/jpeg");
    assertThat(defaults.mediaTypes().get(ArtifactType.CONFIGURATION))
        .containsExactlyInAnyOrder("application/json", "application/yaml", "text/plain");
    assertThat(defaults.largestLimit()).isEqualTo(64L << 20);
    for (ArtifactType type : UploadSettings.UPLOAD_TYPES) {
      assertThat(defaults.mediaTypes().get(type))
          .doesNotContainAnyElementsOf(UploadSettings.ACTIVE_CONTENT);
    }
  }

  @Test
  void theDatabaseTypesHaveNoUploadDefaults() {
    for (ArtifactType type :
        new ArtifactType[] {ArtifactType.REPORT, ArtifactType.PROFILE, ArtifactType.DEFINITION}) {
      assertThatThrownBy(() -> UploadSettings.defaultMaxBytes(type))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> UploadSettings.defaultMediaTypes(type))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void comparesTheEssenceCaseInsensitivelyWithAnyParameters() {
    UploadSettings defaults = UploadSettings.defaults();
    assertThat(UploadSettings.essence("Application/JSON ; charset=\"utf-8\""))
        .isEqualTo("application/json");
    assertThat(UploadSettings.essence("application/json;")).isNull();
    assertThat(UploadSettings.essence("text")).isNull();
    assertThat(UploadSettings.essence("a/" + "b".repeat(300))).isNull();
    assertThat(defaults.allows(ArtifactType.SCHEMA, "application/schema+json")).isTrue();
    assertThat(defaults.allows(ArtifactType.CONFIGURATION, "application/zip")).isFalse();
    assertThat(defaults.allows(ArtifactType.REPORT, "application/json")).isFalse();
  }

  @Test
  void parsesSizesAndLists() {
    assertThat(UploadSettings.parseSize(" 1 ")).isEqualTo(1);
    assertThat(UploadSettings.parseMediaTypes("a/b,,C/D")).containsExactly("a/b", "c/d");
    assertThatThrownBy(() -> UploadSettings.parseSize("0"))
        .hasMessage("use a positive whole number of bytes");
    assertThatThrownBy(() -> UploadSettings.parseMediaTypes("text/plain;charset=utf-8"))
        .hasMessageContaining("without parameters");
    assertThatThrownBy(() -> UploadSettings.parseMediaTypes("text/html"))
        .hasMessageContaining("active content");
    assertThatThrownBy(() -> UploadSettings.parseMediaTypes(","))
        .hasMessageContaining("must not be empty");
  }

  @Test
  void refusesIncompleteSettings() {
    UploadSettings defaults = UploadSettings.defaults();
    Map<ArtifactType, Long> limits = new EnumMap<>(defaults.maxBytes());
    limits.remove(ArtifactType.METHOD);
    assertThatThrownBy(() -> new UploadSettings(limits, defaults.mediaTypes(), 1))
        .isInstanceOf(IllegalArgumentException.class);
    Map<ArtifactType, Set<String>> lists = new EnumMap<>(defaults.mediaTypes());
    lists.put(ArtifactType.METHOD, Set.of());
    assertThatThrownBy(() -> new UploadSettings(defaults.maxBytes(), lists, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new UploadSettings(defaults.maxBytes(), defaults.mediaTypes(), 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
