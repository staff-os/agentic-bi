package io.staffos.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.util.Set;

/** Module boundaries from the design: these fail the build when broken. */
@AnalyzeClasses(packages = "io.staffos", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    /** The reviewer judges a report in isolation: it may not reach the agent, queries or data. */
    @ArchTest
    static final ArchRule REVIEW_IS_ISOLATED =
            classes()
                    .that()
                    .resideInAPackage("io.staffos.review..")
                    .should()
                    .onlyDependOnClassesThat()
                    .resideInAnyPackage(
                            "io.staffos.review..",
                            "io.staffos.common..",
                            "java..",
                            "org.jspecify..");

    /** The model never writes physical SQL: only the query engine compiles or runs SQL. */
    @ArchTest
    static final ArchRule ONLY_THE_ENGINE_TOUCHES_WAREHOUSES =
            noClasses()
                    .that()
                    .resideInAnyPackage(
                            "io.staffos.agent..",
                            "io.staffos.skill..",
                            "io.staffos.evolution..",
                            "io.staffos.app.web..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(
                            "java.sql..",
                            "javax.sql..",
                            "org.springframework.jdbc..",
                            "org.apache.calcite..");

    /** The semantic layer knows nothing about queries, agents or the web. */
    @ArchTest
    static final ArchRule SEMANTIC_LAYER_IS_AT_THE_BOTTOM =
            noClasses()
                    .that()
                    .resideInAPackage("io.staffos.semantic..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(
                            "io.staffos.query..",
                            "io.staffos.agent..",
                            "io.staffos.skill..",
                            "io.staffos.app..",
                            "org.springframework.web..");

    /** Library modules do not depend on the application. */
    @ArchTest
    static final ArchRule MODULES_DO_NOT_DEPEND_ON_THE_APP =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("io.staffos.app..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("io.staffos.app..");

    @ArchTest
    static final ArchRule NO_MODULE_CYCLES =
            slices().matching("io.staffos.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule CALCULATIONS_DO_NOT_READ_PREVIEWS =
            noClasses()
                    .that()
                    .haveNameMatching(
                            ".*\\.(DrilldownTool|LayeredDrillTool|EvolutionService|Replayer|GoalActuals"
                                + "|ReconciliationQueries|AnalysisCalculations|WidgetPivots)(\\$.*)?")
                    .should()
                    .callMethodWhere(
                            DescribedPredicate.describe(
                                    "调用问数预览入口",
                                    call ->
                                            call.getTargetOwner().isAssignableTo(QueryService.class)
                                                    && Set.of("execute", "answer", "probe")
                                                            .contains(call.getTarget().getName())))
                    .because("归因、回放、试算和对账必须经 QueryService.page、allRows 或 analysisData 读取整页并核对完整性");

    /** Controllers reach the platform only through services; they never use JDBC. */
    @ArchTest
    static final ArchRule CONTROLLERS_STAY_THIN =
            noClasses()
                    .that()
                    .resideInAPackage("io.staffos.app.web..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(
                            "io.staffos.query.exec..",
                            "io.staffos.query.demo..",
                            "io.staffos.datasource.jdbc..",
                            "io.staffos.datasource.crypto..");

    /**
     * What is done for a user reads the tenant's view of the semantic layer. Only publishing,
     * governance and maintenance that covers every tenant may read the whole snapshot.
     */
    @ArchTest
    static final ArchRule READERS_USE_THE_TENANT_VIEW =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("io.staffos.semantic..")
                    .and()
                    .doNotHaveFullyQualifiedName("io.staffos.modeling.ModelingService")
                    .and()
                    .doNotHaveFullyQualifiedName("io.staffos.metrics.MetricService")
                    .and()
                    .doNotHaveFullyQualifiedName("io.staffos.dashboard.DashboardService")
                    .and()
                    .doNotHaveFullyQualifiedName("io.staffos.evolution.EvolutionService")
                    .and()
                    .resideOutsideOfPackage("io.staffos.freshness..")
                    .and()
                    .resideOutsideOfPackage("io.staffos.app.store..")
                    .and()
                    .resideOutsideOfPackage("io.staffos.app.config..")
                    .should()
                    .callMethodWhere(wholeSnapshot());

    /** Only checks that must cover every tenant look behind a view. */
    @ArchTest
    static final ArchRule VIEWS_STAY_CLOSED =
            noClasses()
                    .that()
                    .resideOutsideOfPackages(
                            "io.staffos.semantic..",
                            "io.staffos.modeling..",
                            "io.staffos.metrics..")
                    .should()
                    .callMethod(SemanticModel.class, "unfiltered");

    private static DescribedPredicate<JavaMethodCall> wholeSnapshot() {
        return DescribedPredicate.describe(
                "read the snapshot of every tenant",
                call ->
                        call.getTarget().getName().equals("current")
                                && call.getTarget().getRawParameterTypes().isEmpty()
                                && call.getTargetOwner().isAssignableTo(SemanticRepository.class));
    }
}
