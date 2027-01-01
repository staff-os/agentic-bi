package io.staffos.metrics;

import static io.staffos.metrics.MetricFixture.ADA;
import static io.staffos.metrics.MetricFixture.ALICE;
import static io.staffos.metrics.MetricFixture.SAM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.mask.MaskPattern;
import io.staffos.metrics.CaliberChange.Status;
import io.staffos.metrics.MetricService.NewComposite;
import io.staffos.metrics.MetricViews.MetricDetail;
import io.staffos.query.QueryLimits;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.Aggregation;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.Polarity;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.DependentAssetProvider.AssetUse;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class MetricServiceTest {
    private final MetricFixture f = new MetricFixture();

    /** gmv without the test-account filter, but only paid orders above 0. */
    private static Definition gmvPositive() {
        return new Definition(
                new Aggregation(AggFunction.SUM, "pay_amount"),
                null,
                null,
                List.of(
                        new FieldFilter("is_test_account", "eq", List.of(0)),
                        new FieldFilter("channel", "ne", List.of("直播"))),
                "dt",
                Additivity.ADDITIVE,
                null);
    }

    private static NewComposite aov() {
        return new NewComposite(
                "aov",
                "客单价",
                List.of("平均订单金额"),
                "每笔订单的平均支付金额",
                "元",
                "currency",
                Polarity.HIGHER_BETTER,
                "gmv / order_cnt",
                "经营周报需要客单价");
    }

    private static final io.staffos.common.Scope OTHER =
            new io.staffos.common.Scope(
                    "other",
                    "w",
                    "ada",
                    java.util.Set.of(io.staffos.common.Scope.ADMIN),
                    java.util.Map.of(),
                    3);

    /** 同名用户在另一租户既看不到也不能处理本租户的指标和口径评审。 */
    @Test
    void newMetricsAndReviewsStayInTheirTenant() {
        f.service.createComposite(SAM, aov(), null);
        assertThat(f.service.read().reviews(ADA)).hasSize(1);
        assertThat(f.service.read().reviews(OTHER)).isEmpty();
        assertThat(f.service.read().catalog(OTHER)).noneMatch(r -> r.key().equals("aov"));
        assertThatThrownBy(() -> f.service.read().detail(OTHER, "aov")).hasMessageContaining("不存在");
        assertThatThrownBy(() -> f.service.approve(OTHER, "aov", 1, null))
                .hasMessageContaining("不存在");

        f.service.approve(ADA, "aov", 1, null);
        assertThat(f.semantics.current().owner(SemanticModel.Owned.METRIC, "aov"))
                .contains(SAM.tenant());
        assertThat(f.semantics.current(OTHER).metric("aov")).isEmpty();
        assertThat(f.semantics.current(ALICE).metric("aov")).isPresent();

        var fresh = new InMemorySemanticRepository(DemoModel.load(MetricFixture.ANCHOR));
        f.restarted(fresh).restore();
        assertThat(fresh.forTenant("other").metric("aov")).as("after a restart").isEmpty();
        assertThat(fresh.current(ALICE).metric("aov")).isPresent();
    }

    /** 升级前的定义没有租户，归属沿用来源数据集。 */
    @Test
    void aDefinitionWithoutATenantBelongsToTheOwnerOfItsSource() {
        f.service.createComposite(SAM, aov(), null);
        f.service.approve(ADA, "aov", 1, null);
        var d = f.store.composite("aov").orElseThrow();
        f.store.saveComposite(
                new CompositeDefinition(
                        d.key(),
                        d.name(),
                        d.synonyms(),
                        d.description(),
                        d.domain(),
                        d.unit(),
                        d.format(),
                        d.polarity(),
                        d.owner(),
                        d.active(),
                        d.createdBy(),
                        d.createdAt(),
                        d.type(),
                        null));
        var shared = new InMemorySemanticRepository(DemoModel.load(MetricFixture.ANCHOR));
        f.restarted(shared).restore();
        assertThat(shared.current().owner(SemanticModel.Owned.METRIC, "aov")).isEmpty();
        var owned =
                new InMemorySemanticRepository(
                        DemoModel.load(MetricFixture.ANCHOR).toBuilder()
                                .own(SemanticModel.Owned.METRIC, "order_cnt", "acme")
                                .build());
        f.restarted(owned).restore();
        assertThat(owned.current().owner(SemanticModel.Owned.METRIC, "aov")).contains("acme");
    }

    @Test
    void catalogListsVisibleMetricsWithTheirDefinitions() {
        var rows = f.service.read().catalog(ALICE);
        assertThat(rows)
                .extracting(MetricViews.MetricEntry::key)
                .contains("gmv", "order_cnt", "pay_cvr")
                .doesNotContain("stock_qty");
        var gmv = rows.stream().filter(r -> r.key().equals("gmv")).findFirst().orElseThrow();
        assertThat(gmv.currentCaliber()).isEqualTo("gmv@v2");
        assertThat(gmv.definition()).contains("求和").contains("等于 0");
        assertThat(gmv.pending()).isNull();
    }

    @Test
    void detailShowsLineageVersionsAndWhatTheViewerMayDo() {
        MetricDetail d = f.service.read().detail(ALICE, "gmv");
        assertThat(d.current()).isNotNull();
        assertThat(d.lineage().table()).isEqualTo("fct_trade_di");
        assertThat(d.lineage().fields()).anyMatch(s -> s.contains("pay_amount"));
        assertThat(d.versions())
                .extracting(MetricViews.CaliberVersion::status)
                .containsExactly("retired", "current");
        assertThat(d.versions().get(1).diff()).anyMatch(s -> s.contains("新增"));
        assertThat(d.actions().edit()).isFalse();
        assertThat(d.editor()).isNull();
        assertThat(d.verifiedQuestions()).isNotEmpty();

        MetricDetail steward = f.service.read().detail(SAM, "pay_cvr");
        assertThat(steward.actions().edit()).isTrue();
        assertThat(steward.actions().rollback()).isTrue();
        assertThat(steward.editor()).isNotNull();
        assertThat(steward.editor().fields())
                .extracting(MetricViews.EditorField::key)
                .contains("channel");
        assertThat(steward.editor().dimensions())
                .extracting(MetricViews.KeyName::key)
                .contains("area");
    }

    @Test
    void hiddenMetricsAreNotFound() {
        assertThatThrownBy(() -> f.service.read().detail(ALICE, "stock_qty"))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    /** gmv 只统计金额不超过 {@code ceiling} 的成交，按 {@code timeField} 归属日期。 */
    private static Definition gmvUpTo(int ceiling, String timeField) {
        return new Definition(
                new Aggregation(AggFunction.SUM, "pay_amount"),
                null,
                null,
                List.of(
                        new FieldFilter("is_test_account", "eq", List.of(0)),
                        new FieldFilter("pay_amount", "lte", List.of(ceiling))),
                timeField,
                Additivity.ADDITIVE,
                null);
    }

    private static Replay split(MetricFixture f, Definition d) {
        f.service.create(SAM, "gmv", d, "调整统计范围");
        return f.service.replay(SAM, "gmv", 3, "channel");
    }

    @Test
    void aSplitKeepsTheLargestDifferencesOfAllValues() {
        // 渠道001 到 渠道060 各成交 1000 到 60000，连同原有 4 个渠道共 64 个取值。
        // 新口径去掉超过 30000 的成交，差值最大的渠道按名称排在 20 名之后。
        f.addChannels(60, i -> i * 1000);
        Replay run = split(f, gmvUpTo(30_000, "dt"));
        assertThat(run.breakdown())
                .extracting(Replay.Compared::label)
                .contains("渠道060", "渠道059", "渠道058");
        assertThat(run.breakdown()).hasSize(Replayer.SPLIT_ROWS);
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(64, false));
        assertThat(run.breakdown().subList(4, 20))
                .extracting(Replay.Compared::label)
                .containsExactlyElementsOf(
                        IntStream.range(0, 16).mapToObj(i -> "渠道%03d".formatted(60 - i)).toList());
        assertThat(run.breakdown().get(4))
                .isEqualTo(new Replay.Compared("渠道060", 60_000.0, null, null));
    }

    @Test
    void aValueBothCalibersHaveIsNeverShownOnOneSideOnly() {
        // 新口径按结算日期统计。前 30 个渠道不在上周结算，新口径因此少 30 个取值，
        // 两个口径各自的前 20 个取值不同。
        f.addChannels(60, i -> i * 1000);
        f.addSettlementDate(30);
        Replay run = split(f, gmvUpTo(1_000_000, "settle_dt"));
        assertThat(run.breakdown())
                .filteredOn(r -> r.label().startsWith("渠道"))
                .isNotEmpty()
                .allSatisfy(r -> {
                    int i = Integer.parseInt(r.label().substring(2));
                    assertThat(r.before()).as("旧口径 " + r.label()).isEqualTo(i * 1000.0);
                    if (i <= 30) {
                        assertThat(r.after()).as("新口径 " + r.label()).isNull();
                    } else {
                        assertThat(r.after()).as("新口径 " + r.label()).isEqualTo(i * 1000.0);
                    }
                });
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(64, false));
    }

    @Test
    void aSplitBeyondTheRowLimitSaysSoAndStillPairsWhatItRead() {
        Duration timeout = Duration.ofSeconds(30);
        MetricFixture small = new MetricFixture(new QueryLimits(20, 30, 20, timeout, timeout));
        small.addChannels(60, i -> i * 1000);
        small.addSettlementDate(10);
        Replay run = split(small, gmvUpTo(1_000_000, "settle_dt"));
        // 两个口径在同一条查询里截断，读到的每个取值两侧都完整，单侧有值就是另一侧确实没有数据。
        assertThat(run.breakdown())
                .filteredOn(r -> r.label().startsWith("渠道"))
                .isNotEmpty()
                .allSatisfy(r -> {
                    int i = Integer.parseInt(r.label().substring(2));
                    assertThat(r.before()).isEqualTo(i * 1000.0);
                    assertThat(r.after()).isEqualTo(i <= 10 ? null : Double.valueOf(i * 1000.0));
                });
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(30, true));
    }

    /** 取值个数刚好等于行数上限时已经读全。 */
    @Test
    void aSplitThatExactlyFillsTheRowLimitIsComplete() {
        Duration timeout = Duration.ofSeconds(30);
        MetricFixture exact = new MetricFixture(new QueryLimits(20, 64, 20, timeout, timeout));
        exact.addChannels(60, i -> i * 1000);
        Replay run = split(exact, gmvUpTo(1_000_000, "dt"));
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(64, false));
    }

    @Test
    void aSplitOfANewMetricListsTheLargestValuesFirst() {
        f.addChannels(60, i -> i * 1000);
        Replay run = f.service.previewComposite(SAM, aov(), "channel");
        assertThat(run.breakdown().getFirst().label()).isEqualTo("渠道060");
        assertThat(run.breakdown()).hasSize(Replayer.SPLIT_ROWS);
        assertThat(run.breakdown())
                .extracting(Replay.Compared::after)
                .isSortedAccordingTo(Comparator.reverseOrder());
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(64, false));
    }

    @Test
    void valuesThatReadTheSameWhenMaskedAreComparedSeparately() {
        // 5 个渠道脱敏后都显示为「渠****」。前 2 个不在上周结算，第 5 个超过新口径的金额上限。
        f.addChannels(5, i -> i * 1000);
        f.addSettlementDate(2);
        f.maskChannels(MaskPattern.FIRST_CHAR);
        Replay run = split(f, gmvUpTo(4_000, "settle_dt"));
        assertThat(run.breakdown())
                .filteredOn(r -> r.label().equals("渠****"))
                .extracting(Replay.Compared::before, Replay.Compared::after)
                .containsExactlyInAnyOrder(
                        tuple(1000.0, null),
                        tuple(2000.0, null),
                        tuple(3000.0, 3000.0),
                        tuple(4000.0, 4000.0),
                        tuple(5000.0, null));
        assertThat(run.breakdown()).noneMatch(r -> r.label().contains("渠道"));
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(9, false));
    }

    @Test
    void aSplitOfANewMetricPutsNegativeValuesLast() {
        // 渠道001 到 渠道025 为 -1000 到 -25000，渠道026 到 渠道030 为 26 到 30。
        f.addChannels(30, i -> i <= 25 ? i * -1000 : i);
        Replay run = f.service.previewComposite(SAM, aov(), "channel");
        assertThat(run.breakdown())
                .hasSize(Replayer.SPLIT_ROWS)
                .extracting(Replay.Compared::after)
                .isSortedAccordingTo(Comparator.reverseOrder());
        assertThat(run.breakdown())
                .extracting(Replay.Compared::label)
                .contains("渠道026", "渠道030")
                .doesNotContain("渠道025");
    }

    @Test
    void aFullyMaskedSplitOfANewMetricKeepsEveryValue() {
        f.addChannels(30, i -> i * 1000);
        f.maskChannels(MaskPattern.FULL);
        Replay run = f.service.previewComposite(SAM, aov(), "channel");
        assertThat(run.breakdown())
                .hasSize(Replayer.SPLIT_ROWS)
                .allMatch(r -> r.label().equals(MaskPattern.FULL_MASK) && r.before() == null);
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(34, false));
    }

    @Test
    void aChangedCompositeIsSplitUnderBothExpressions() {
        f.service.createComposite(SAM, aov(), null);
        f.service.approve(ADA, "aov", 1, null);
        f.addChannels(3, i -> i * 1000);
        f.maskChannels(MaskPattern.FIRST_CHAR);
        f.service.create(SAM, "aov", Definition.composite("gmv / order_cnt * 2"), "改为双倍");
        Replay run = f.service.replay(SAM, "aov", 2, "channel");
        assertThat(run.coverage()).isEqualTo(new Replay.Coverage(7, false));
        assertThat(run.breakdown())
                .hasSize(7)
                .allSatisfy(r -> {
                    assertThat(r.before()).isNotNull();
                    assertThat(r.after()).isEqualTo(r.before() * 2);
                });
        // 临时指标只在试算的副本里，不进入语义层。
        assertThat(f.semantics.current().metric("replay_before")).isEmpty();
    }

    @Test
    void aRunWithoutASplitHasNoCoverage() {
        f.service.create(SAM, "gmv", gmvPositive(), "原因");
        assertThat(f.service.replay(SAM, "gmv", 3, null).coverage()).isNull();
    }

    /** 预览行数可以配置，趋势不能跟着变短。 */
    @Test
    void trendHasEightWeeksHoweverShortThePreviewIs() {
        Duration timeout = Duration.ofSeconds(30);
        MetricFixture preview = new MetricFixture(new QueryLimits(20, 64, 1, timeout, timeout));
        assertThat(preview.service.read().trend(SAM, "gmv")).hasSize(Replayer.WEEKS);
    }

    @Test
    void trendHasEightWeeks() {
        assertThat(f.service.read().trend(SAM, "gmv")).hasSize(Replayer.WEEKS);
    }

    @Test
    void analystsCannotChangeCalibers() {
        assertThatThrownBy(() -> f.service.create(ALICE, "gmv", gmvPositive(), "原因"))
                .isInstanceOf(BiException.class)
                .extracting(e -> ((BiException) e).code())
                .isEqualTo(ErrorCode.PERMISSION_DENIED);
    }

    @Test
    void aChangeGoesFromDraftThroughReviewToTheCurrentCaliber() {
        f.uses.add(new AssetUse("dashboard", "d1", "gmv 看板", "bob", "default", true));
        CaliberChange draft = f.service.create(SAM, "gmv", gmvPositive(), "直播渠道单独核算");
        assertThat(draft.caliberId()).isEqualTo("gmv@v3");
        assertThat(f.service.read().catalog(SAM))
                .filteredOn(r -> r.key().equals("gmv"))
                .extracting(MetricViews.MetricEntry::pending)
                .containsExactly("draft");

        Replay run = f.service.replay(SAM, "gmv", 3, "channel");
        assertThat(run.weeks()).hasSize(Replayer.WEEKS);
        assertThat(run.weeks()).allMatch(r -> r.after() != null && r.before() != null);
        assertThat(run.weeks()).allMatch(r -> r.after() <= r.before());
        assertThat(run.breakdown())
                .filteredOn(r -> r.label().equals("直播"))
                .allMatch(r -> r.after() == null || r.after() == 0);

        CaliberChange review = f.service.submit(SAM, "gmv", 3, null);
        assertThat(review.status()).isEqualTo(Status.REVIEW);
        assertThat(review.replay()).isNotNull();
        assertThat(f.service.read().reviews(ADA))
                .extracting(MetricViews.CaliberReview::caliberId)
                .containsExactly("gmv@v3");

        MetricDetail mine = f.service.read().detail(SAM, "gmv");
        assertThat(mine.actions().review()).isFalse();
        assertThat(mine.actions().note()).contains("等待");
        assertThatThrownBy(() -> f.service.approve(SAM, "gmv", 3, null))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("不能评审自己");

        CaliberChange active = f.service.approve(ADA, "gmv", 3, "同意");
        assertThat(active.status()).isEqualTo(Status.ACTIVE);
        assertThat(f.semantics.current().metric("gmv").orElseThrow().defaultCaliber())
                .isEqualTo("gmv@v3");
        assertThat(f.semantics.current().verifiedQueries())
                .filteredOn(q -> q.metrics().contains("gmv"))
                .allMatch(q -> q.status() == VerifiedQueryStatus.NEEDS_REVIEW);
        assertThat(f.store.pointers())
                .extracting(DefaultPointer::caliberId)
                .containsExactly("gmv@v3");
        assertThat(f.told)
                .extracting(MetricNotifier.Recipient::user)
                .contains("sam", "bob", "trade-data-team")
                .doesNotContain("ada");
        assertThat(f.notices.get(0).kind()).isEqualTo("approved");
        assertThat(f.notices.get(0).before()).contains("等于 0");
        assertThat(f.notices.get(0).after()).contains("直播");

        MetricDetail after = f.service.read().detail(ALICE, "gmv");
        assertThat(after.versions())
                .extracting(MetricViews.CaliberVersion::status)
                .containsExactly("retired", "active", "current");
        assertThat(after.versions().get(2).reviewedBy()).isEqualTo("ada");
    }

    @Test
    void aRejectedChangeGoesBackToDraftWithTheComment() {
        f.service.create(SAM, "gmv", gmvPositive(), "直播渠道单独核算");
        f.service.submit(SAM, "gmv", 3, null);
        assertThatThrownBy(() -> f.service.reject(ADA, "gmv", 3, " ")).hasMessageContaining("评审意见");
        CaliberChange back = f.service.reject(ADA, "gmv", 3, "直播也要算进 GMV");
        assertThat(back.status()).isEqualTo(Status.DRAFT);
        assertThat(back.reviewComment()).isEqualTo("直播也要算进 GMV");
        assertThat(f.told).extracting(MetricNotifier.Recipient::user).containsExactly("sam");
        assertThat(f.semantics.current().metric("gmv").orElseThrow().defaultCaliber())
                .isEqualTo("gmv@v2");

        f.service.update(SAM, "gmv", 3, gmvPositive(), "只剔除测试账号以外的直播退款");
        f.service.submit(SAM, "gmv", 3, null);
        f.service.withdraw(SAM, "gmv", 3);
        f.service.delete(SAM, "gmv", 3);
        assertThat(f.store.changes()).isEmpty();
    }

    @Test
    void onlyOneOpenChangeAndOnlyItsAuthorEditsIt() {
        f.service.create(SAM, "gmv", gmvPositive(), "原因");
        assertThatThrownBy(() -> f.service.create(ADA, "gmv", gmvPositive(), "原因"))
                .hasMessageContaining("未完成");
        assertThatThrownBy(() -> f.service.update(ADA, "gmv", 3, gmvPositive(), "原因"))
                .hasMessageContaining("只有提交人");
        MetricDetail forAda = f.service.read().detail(ADA, "gmv");
        assertThat(forAda.actions().edit()).isFalse();
        assertThat(forAda.actions().note()).contains("sam");
    }

    @Test
    void anUnchangedCaliberCannotBeSubmitted() {
        var same = Definition.of(f.semantics.current().caliber("gmv@v2").orElseThrow());
        f.service.create(SAM, "gmv", same, "原因");
        assertThatThrownBy(() -> f.service.submit(SAM, "gmv", 3, null))
                .hasMessageContaining("没有变化");
    }

    @Test
    void definitionsAreChecked() {
        var tooWide =
                new Definition(
                        new Aggregation(AggFunction.COUNT_DISTINCT, "order_cnt"),
                        null,
                        null,
                        List.of(),
                        "dt",
                        Additivity.ADDITIVE,
                        null);
        assertThatThrownBy(() -> f.service.create(SAM, "order_cnt", tooWide, "原因"))
                .hasMessageContaining("不可加");
        var missing =
                new Definition(
                        new Aggregation(AggFunction.SUM, "nope"),
                        null,
                        null,
                        List.of(),
                        "dt",
                        Additivity.ADDITIVE,
                        null);
        assertThatThrownBy(() -> f.service.create(SAM, "order_cnt", missing, "原因"))
                .hasMessageContaining("nope");
        var dimensionSum =
                new Definition(
                        new Aggregation(AggFunction.SUM, "channel"),
                        null,
                        null,
                        List.of(),
                        "dt",
                        Additivity.ADDITIVE,
                        null);
        assertThatThrownBy(() -> f.service.create(SAM, "order_cnt", dimensionSum, "原因"))
                .hasMessageContaining("不是度量");
        var badFilter =
                new Definition(
                        new Aggregation(AggFunction.SUM, "order_cnt"),
                        null,
                        null,
                        List.of(new FieldFilter("channel", "eq", List.of())),
                        "dt",
                        Additivity.ADDITIVE,
                        null);
        assertThatThrownBy(() -> f.service.create(SAM, "order_cnt", badFilter, "原因"))
                .hasMessageContaining("缺少取值");
        var badTime =
                new Definition(
                        new Aggregation(AggFunction.SUM, "order_cnt"),
                        null,
                        null,
                        List.of(),
                        "channel",
                        Additivity.ADDITIVE,
                        null);
        assertThatThrownBy(() -> f.service.create(SAM, "order_cnt", badTime, "原因"))
                .hasMessageContaining("时间字段");
        assertThatThrownBy(() -> f.service.create(SAM, "order_cnt", gmvPositive(), " "))
                .hasMessageContaining("原因");
        assertThatThrownBy(() -> f.service.create(SAM, "order_cnt", gmvPositive(), "长".repeat(501)))
                .hasMessageContaining("500");
    }

    @Test
    void rollbackGoesToThePreviousActiveVersion() {
        var prev = f.service.rollback(SAM, "pay_cvr", "v2 漏了一个渠道");
        assertThat(prev.id()).isEqualTo("pay_cvr@v1");
        assertThat(f.semantics.current().metric("pay_cvr").orElseThrow().defaultCaliber())
                .isEqualTo("pay_cvr@v1");
        assertThat(f.notices)
                .extracting(MetricNotifier.Notice::kind)
                .containsExactly("rolled_back");
        assertThatThrownBy(() -> f.service.rollback(SAM, "pay_cvr", "再回滚"))
                .hasMessageContaining("没有可以回滚");
        assertThatThrownBy(() -> f.service.rollback(SAM, "gmv", "原因"))
                .hasMessageContaining("没有可以回滚");
    }

    @Test
    void aCompositeMetricIsReviewedThenQueryable() {
        Replay preview = f.service.previewComposite(SAM, aov(), "area");
        assertThat(preview.weeks()).allMatch(r -> r.before() == null && r.after() != null);
        assertThat(preview.breakdown()).extracting(Replay.Compared::label).contains("华东");

        CaliberChange first = f.service.createComposite(SAM, aov(), null);
        assertThat(first.status()).isEqualTo(Status.REVIEW);
        assertThat(f.service.read().catalog(SAM))
                .filteredOn(r -> r.key().equals("aov"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.pendingNew()).isTrue();
                    assertThat(r.definition()).contains("GMV").contains("÷");
                });
        assertThat(f.service.read().catalog(ALICE)).noneMatch(r -> r.key().equals("aov"));
        assertThat(f.service.read().detail(ADA, "aov").actions().review()).isTrue();
        assertThat(f.service.read().reviews(ADA))
                .singleElement()
                .satisfies(r -> assertThat(r.newMetric()).isTrue());

        f.service.approve(ADA, "aov", 1, null);
        assertThat(f.semantics.current().metric("aov")).isPresent();
        assertThat(f.store.composite("aov").orElseThrow().active()).isTrue();
        MetricDetail d = f.service.read().detail(ALICE, "aov");
        assertThat(d.type()).isEqualTo("composite");
        assertThat(d.lineage().inputs())
                .extracting(MetricViews.KeyName::key)
                .containsExactly("gmv", "order_cnt");
        assertThat(f.service.read().detail(ALICE, "gmv").composites())
                .extracting(MetricViews.KeyName::key)
                .containsExactly("aov");
        assertThat(f.service.read().trend(ALICE, "aov")).hasSize(Replayer.WEEKS);
    }

    @Test
    void compositeRequestsAreChecked() {
        NewComposite base = aov();
        assertThatThrownBy(() ->
                        f.service.createComposite(
                                SAM, with(base, "GMV", base.name(), base.expression()), null))
                .hasMessageContaining("标识");
        assertThatThrownBy(() ->
                        f.service.createComposite(
                                SAM, with(base, "gmv", base.name(), base.expression()), null))
                .hasMessageContaining("已有");
        assertThatThrownBy(() ->
                        f.service.createComposite(
                                SAM, with(base, "aov", "GMV", base.expression()), null))
                .hasMessageContaining("已被");
        assertThatThrownBy(() ->
                        f.service.createComposite(
                                SAM, with(base, "aov", base.name(), "gmv / stock_qty"), null))
                .hasMessageContaining("不是你可见的指标");
        assertThatThrownBy(() ->
                        f.service.createComposite(
                                SAM, with(base, "aov", base.name(), "sum(gmv)"), null))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> f.service.createComposite(ALICE, base, null))
                .hasMessageContaining("数据管理员");
        assertThat(f.store.composites()).isEmpty();
    }

    @Test
    void deletingTheFirstDraftOfACompositeDeletesIt() {
        f.service.createComposite(SAM, aov(), null);
        f.service.withdraw(SAM, "aov", 1);
        f.service.delete(SAM, "aov", 1);
        assertThat(f.store.composites()).isEmpty();
        assertThat(f.service.read().catalog(SAM)).noneMatch(r -> r.key().equals("aov"));
    }

    @Test
    void approvedChangesComeBackAfterARestart() {
        f.service.create(SAM, "gmv", gmvPositive(), "直播渠道单独核算");
        f.service.submit(SAM, "gmv", 3, null);
        f.service.approve(ADA, "gmv", 3, null);
        f.service.createComposite(SAM, aov(), null);
        f.service.approve(ADA, "aov", 1, null);
        f.service.rollback(SAM, "pay_cvr", "回到对账口径");
        f.service.create(SAM, "order_cnt", gmvPositive(), "只是草稿");

        var fresh = new InMemorySemanticRepository(DemoModel.load(MetricFixture.ANCHOR));
        int applied = f.restarted(fresh).restore();
        assertThat(applied).isEqualTo(5);
        var m = fresh.current();
        assertThat(m.metric("gmv").orElseThrow().defaultCaliber()).isEqualTo("gmv@v3");
        assertThat(m.caliber("gmv@v3").orElseThrow().status()).isEqualTo(CaliberStatus.ACTIVE);
        assertThat(m.metric("aov").orElseThrow().defaultCaliber()).isEqualTo("aov@v1");
        assertThat(m.metric("pay_cvr").orElseThrow().defaultCaliber()).isEqualTo("pay_cvr@v1");
        assertThat(m.caliber("order_cnt@v2")).isEmpty();
        assertThat(f.restarted(fresh).restore()).isEqualTo(3);
    }

    @Test
    void storedRecordsThatNoLongerFitAreSkipped() {
        f.store.insert(
                new CaliberChange(
                        "gmv@v2",
                        "gmv",
                        2,
                        "ds_trade",
                        gmvPositive(),
                        "重复",
                        Status.ACTIVE,
                        "sam",
                        java.time.Instant.EPOCH,
                        null,
                        "ada",
                        null,
                        null,
                        null,
                        java.time.Instant.EPOCH,
                        null,
                        null));
        f.store.insert(
                new CaliberChange(
                        "refund_amount@v2",
                        "refund_amount",
                        2,
                        "ds_gone",
                        gmvPositive(),
                        "数据集没了",
                        Status.ACTIVE,
                        "sam",
                        java.time.Instant.EPOCH,
                        null,
                        "ada",
                        null,
                        null,
                        null,
                        java.time.Instant.EPOCH,
                        null,
                        null));
        f.store.savePointer(
                new DefaultPointer(
                        "refund_amount", "refund_amount@v2", "ada", java.time.Instant.EPOCH, null));
        f.store.savePointer(
                new DefaultPointer("nope", "nope@v1", "ada", java.time.Instant.EPOCH, null));
        assertThat(f.service.restore()).isZero();
        assertThat(f.semantics.current().metric("refund_amount").orElseThrow().defaultCaliber())
                .isEqualTo("refund_amount@v1");
    }

    @Test
    void anAtomicMetricIsReviewedQueryableAndRestored() {
        var options = f.service.read().atomicOptions(SAM);
        assertThat(options).extracting(MetricViews.AtomicDatasetOption::key).contains("ds_trade");
        assertThat(options)
                .filteredOn(o -> o.key().equals("ds_trade"))
                .singleElement()
                .satisfies(o -> {
                    assertThat(o.defaultTimeField()).isEqualTo("dt");
                    assertThat(o.fields())
                            .extracting(MetricViews.EditorField::key)
                            .contains("pay_amount", "dt");
                    assertThat(o.dimensions())
                            .extracting(MetricViews.KeyName::key)
                            .contains("area");
                });
        assertThatThrownBy(() -> f.service.read().atomicOptions(ALICE))
                .hasMessageContaining("数据管理员");

        NewAtomic netGmv =
                new NewAtomic(
                        "net_gmv",
                        "净成交额",
                        List.of("净GMV"),
                        "非测试账号的有效支付金额",
                        "ds_trade",
                        "元",
                        "currency",
                        Polarity.HIGHER_BETTER,
                        gmvPositive(),
                        "核算直播以外的有效成交额");

        Replay preview = f.service.previewAtomic(SAM, netGmv, "area");
        assertThat(preview.weeks()).allMatch(r -> r.before() == null && r.after() != null);
        assertThat(preview.breakdown()).extracting(Replay.Compared::label).contains("华东");

        CaliberChange first = f.service.createAtomic(SAM, netGmv, "area");
        assertThat(first.status()).isEqualTo(Status.REVIEW);
        assertThat(first.dataset()).isEqualTo("ds_trade");
        assertThat(f.service.read().catalog(SAM))
                .filteredOn(r -> r.key().equals("net_gmv"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.type()).isEqualTo("atomic");
                    assertThat(r.pendingNew()).isTrue();
                    assertThat(r.definition()).contains("求和");
                });
        assertThat(f.service.read().catalog(ALICE)).noneMatch(r -> r.key().equals("net_gmv"));
        MetricDetail pending = f.service.read().detail(ADA, "net_gmv");
        assertThat(pending.type()).isEqualTo("atomic");
        assertThat(pending.lineage().dataset()).isEqualTo("ds_trade");
        assertThat(pending.actions().review()).isTrue();

        // Reject -> edit draft -> resubmit -> approve.
        f.service.reject(ADA, "net_gmv", 1, "补充原因");
        f.service.update(SAM, "net_gmv", 1, gmvPositive(), "按财务口径新增有效成交额");
        f.service.submit(SAM, "net_gmv", 1, null);
        f.service.approve(ADA, "net_gmv", 1, "同意");

        assertThat(f.semantics.current().metric("net_gmv"))
                .isPresent()
                .get()
                .satisfies(x -> {
                    assertThat(x.type())
                            .isEqualTo(io.staffos.semantic.model.Enums.MetricType.ATOMIC);
                    assertThat(x.defaultCaliber()).isEqualTo("net_gmv@v1");
                });
        assertThat(f.service.read().trend(ALICE, "net_gmv")).hasSize(Replayer.WEEKS);

        var fresh = new InMemorySemanticRepository(DemoModel.load(MetricFixture.ANCHOR));
        f.restarted(fresh).restore();
        assertThat(fresh.current().metric("net_gmv"))
                .isPresent()
                .get()
                .satisfies(x -> {
                    assertThat(x.type())
                            .isEqualTo(io.staffos.semantic.model.Enums.MetricType.ATOMIC);
                    assertThat(x.defaultCaliber()).isEqualTo("net_gmv@v1");
                });
    }

    @Test
    void atomicRequestsAreCheckedAndDeletable() {
        NewAtomic badDataset =
                new NewAtomic(
                        "bad_atomic",
                        "无效原子",
                        List.of(),
                        "",
                        "ds_gone",
                        "元",
                        "number",
                        Polarity.HIGHER_BETTER,
                        gmvPositive(),
                        "原因");
        assertThatThrownBy(() -> f.service.createAtomic(SAM, badDataset, null))
                .hasMessageContaining("来源数据集");
        assertThat(f.store.composites()).isEmpty();

        NewAtomic ok =
                new NewAtomic(
                        "temp_atomic",
                        "临时原子指标",
                        List.of(),
                        "",
                        "ds_trade",
                        "元",
                        "number",
                        Polarity.HIGHER_BETTER,
                        gmvPositive(),
                        "临时测试");
        f.service.createAtomic(SAM, ok, null);
        f.service.withdraw(SAM, "temp_atomic", 1);
        f.service.delete(SAM, "temp_atomic", 1);
        assertThat(f.store.composites()).isEmpty();
        assertThat(f.service.read().catalog(SAM)).noneMatch(r -> r.key().equals("temp_atomic"));
    }

    private static NewComposite with(NewComposite b, String key, String name, String expression) {
        return new NewComposite(
                key,
                name,
                b.synonyms(),
                b.description(),
                b.unit(),
                b.format(),
                b.polarity(),
                expression,
                b.reason());
    }
}
