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
    /** 登记前确认结果只用于展示，或查询没有分组，只返回一行。 */
    private static final String PREVIEW_READERS =
            "io\\.staffos\\.("
                    // 问数答案、口径沉淀试查和归因步骤的展示
                    + "agent\\.(AgentService|ProjectionTurn|VerifiedQuestionService)"
                    + "|agent\\.tool\\.SemanticQueryTool"
                    // 没有分组，只返回一行合计，或只看有没有数据
                    + "|agent\\.tool\\.(Baseline|MetricChangeTool|MetricPartsTool)"
                    // 分析台、业务对象问数、重算核对、MCP 和查询接口的展示
                    + "|analysis\\.AnalysisService"
                    + "|app\\.intelligence\\.(AnswerEvidence|BusinessExplorer|McpTools)"
                    + "|app\\.web\\.QueryController"
                    // 建模试查和权限预览的展示
                    + "|modeling\\.ModelingService|permission\\.PermissionPreview"
                    + ")(\\$.*)?";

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

    /**
     * 预览行只用于展示，或查询本身只返回一行合计。计算须用全部行，新增的调用方先确认属于哪一类。
     */
    @ArchTest
    static final ArchRule ONLY_KNOWN_READERS_USE_PREVIEWS =
            noClasses()
                    .that()
                    .resideOutsideOfPackage("io.staffos.query..")
                    .and()
                    .haveNameNotMatching(PREVIEW_READERS)
                    .should()
                    .callMethodWhere(preview())
                    .because(
                            "execute、answer 和 probe 只返回预览行。合计、贡献度和逐行判断请用"
                                    + " QueryService.page 或 allRows，确实只用于展示时登记到 PREVIEW_READERS");

    private static DescribedPredicate<JavaMethodCall> preview() {
        return DescribedPredicate.describe(
                "read preview rows",
                call ->
                        Set.of("execute", "answer", "probe").contains(call.getTarget().getName())
                                && call.getTargetOwner().isEquivalentTo(QueryService.class));
    }

    private static DescribedPredicate<JavaMethodCall> wholeSnapshot() {
        return DescribedPredicate.describe(
                "read the snapshot of every tenant",
                call ->
                        call.getTarget().getName().equals("current")
                                && call.getTarget().getRawParameterTypes().isEmpty()
                                && call.getTargetOwner().isAssignableTo(SemanticRepository.class));
    }
}
