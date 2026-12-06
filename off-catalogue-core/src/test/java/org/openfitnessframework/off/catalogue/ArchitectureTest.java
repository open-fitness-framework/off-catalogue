package org.openfitnessframework.off.catalogue;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Layering rules of the core (docs/stack.md). */
class ArchitectureTest {

  private static JavaClasses core;

  @BeforeAll
  static void importCore() {
    core =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("org.openfitnessframework.off.catalogue");
  }

  @Test
  void knowsNoHttpFrameworkTemplatesOrCommands() {
    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("io.javalin..", "org.eclipse.jetty..", "gg.jte..", "picocli..")
        .check(core);
  }

  @Test
  void usesTheNetworkOnlyInTheFetcherAndTheS3BlobStore() {
    noClasses()
        .that()
        .resideOutsideOfPackages("..catalogue.store.s3..", "..catalogue.fetch..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("java.net..", "javax.net..")
        .check(core);
  }

  @Test
  void usesTheAwsSdkOnlyInTheS3BlobStore() {
    noClasses()
        .that()
        .resideOutsideOfPackage("..catalogue.store.s3..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("software.amazon.awssdk..")
        .check(core);
  }
}
