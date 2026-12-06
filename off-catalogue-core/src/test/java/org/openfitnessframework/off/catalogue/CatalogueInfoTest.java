package org.openfitnessframework.off.catalogue;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CatalogueInfoTest {

  @Test
  void tracksTheSpecificationDraft() {
    assertThat(CatalogueInfo.SPEC_VERSION).isEqualTo("0.3-draft");
  }
}
