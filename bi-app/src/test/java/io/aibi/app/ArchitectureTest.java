package io.aibi.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Module boundaries from the design: these fail the build when broken. */
@AnalyzeClasses(packages = "io.aibi", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  /** The reviewer judges a report in isolation: it may not reach the agent, queries or data. */
  @ArchTest
  static final ArchRule REVIEW_IS_ISOLATED =
      classes()
          .that()
          .resideInAPackage("io.aibi.review..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage("io.aibi.review..", "io.aibi.common..", "java..", "org.jspecify..");

  /** The model never writes physical SQL: only the query engine compiles or runs SQL. */
  @ArchTest
  static final ArchRule ONLY_THE_ENGINE_TOUCHES_WAREHOUSES =
      noClasses()
          .that()
          .resideInAnyPackage(
              "io.aibi.agent..", "io.aibi.skill..", "io.aibi.evolution..", "io.aibi.app.web..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "java.sql..", "javax.sql..", "org.springframework.jdbc..", "org.apache.calcite..");

  /** The semantic layer knows nothing about queries, agents or the web. */
  @ArchTest
  static final ArchRule SEMANTIC_LAYER_IS_AT_THE_BOTTOM =
      noClasses()
          .that()
          .resideInAPackage("io.aibi.semantic..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "io.aibi.query..",
              "io.aibi.agent..",
              "io.aibi.skill..",
              "io.aibi.app..",
              "org.springframework.web..");

  /** Library modules do not depend on the application. */
  @ArchTest
  static final ArchRule MODULES_DO_NOT_DEPEND_ON_THE_APP =
      noClasses()
          .that()
          .resideOutsideOfPackage("io.aibi.app..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("io.aibi.app..");

  @ArchTest
  static final ArchRule NO_MODULE_CYCLES =
      slices().matching("io.aibi.(*)..").should().beFreeOfCycles();

  /** Controllers reach the platform only through services; they never use JDBC. */
  @ArchTest
  static final ArchRule CONTROLLERS_STAY_THIN =
      noClasses()
          .that()
          .resideInAPackage("io.aibi.app.web..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "io.aibi.query.exec..",
              "io.aibi.query.demo..",
              "io.aibi.datasource.jdbc..",
              "io.aibi.datasource.crypto..");
}
