package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.datasource.JoinCheck;
import io.staffos.modeling.AutoModeler.Adoption;
import io.staffos.modeling.AutoModeler.Advice;
import io.staffos.modeling.AutoModeler.Relation;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Enums.Additivity;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class AutoModelerTest {
    private final ModelingFixture fx = new ModelingFixture();
    private final JdbcTemplate db = new JdbcTemplate(fx.h2);

    @AfterEach
    void close() {
        fx.close();
    }

    private DatasetRecord create(String table) {
        fx.dataSources.sync("*", "warehouse");
        return fx.service.create(
                "acme",
                "sam",
                new ModelingService.CreateRequest(
                        "demo_" + table, "测试表", null, "trade", "warehouse", table));
    }

    private AutoModeler model(DatasetRecord r) {
        return fx.service.automatic(ModelingFixture.SAM, r.key(), r.draft(), r.version());
    }

    private Advice plan(DatasetRecord r) {
        return model(r).preview(ModelingFixture.SAM, r.version());
    }

    private DatasetSpec apply(DatasetRecord r, Advice a, String... choices) {
        return model(r).apply(
                        ModelingFixture.SAM,
                        new Adoption(r.version(), r.draft(), a.signature(), List.of(choices)));
    }

    private static Relation relation(Advice a, String table) {
        return a.relations().stream()
                .filter(x -> x.table().equals(table))
                .findFirst()
                .orElseThrow(() -> new AssertionError(a));
    }

    @Test
    void draftOnlyThenPublishAndVerifyRealRows() {
        var r = create("fct_traffic_di");
        long version = fx.semantics.current().version();
        var a = plan(r);
        assertThat(a.kind()).isEqualTo("日汇总事实表");
        assertThat(a.grain()).contains("渠道", "统计日期").doesNotContain("手机");
        assertThat(a.fields()).anyMatch(f -> f.key().equals("visitor_phone") && f.protectedField());
        assertThat(a.metrics()).hasSize(1);
        assertThat(a.metrics().getFirst().name()).isEqualTo("浏览量");
        var region = relation(a, "dim_region");
        assertThat(region.status()).as(region.toString()).isEqualTo("READY");
        assertThat(region.sampled()).isPositive().isEqualTo(region.matched());
        var duplicate = relation(a, "dim_channel_group");
        assertThat(duplicate.reason()).contains("不唯一").doesNotContain("直播");
        assertThatThrownBy(() -> apply(r, a, "join:" + duplicate.id()))
                .isInstanceOf(BiException.class);
        var draft =
                apply(
                        r,
                        a,
                        "grain",
                        "metric:" + a.metrics().getFirst().key(),
                        "join:" + region.id());
        assertThat(fx.service.get("acme", r.key()).draft()).isEqualTo(r.draft());
        assertThat(fx.semantics.current().version()).isEqualTo(version);
        assertThat(draft.joins().getFirst().evidence()).isNotBlank();
        var saved = fx.service.save("acme", "sam", r.key(), draft, r.version());
        assertThatThrownBy(() -> model(r)).isInstanceOf(BiException.class);
        fx.service.publish("acme", "sam", r.key(), saved.version());
        var query =
                new SemanticQuery(
                        "semq/v1",
                        null,
                        List.of(SemanticQuery.MetricRef.of(draft.metrics().getFirst().key())),
                        List.of(),
                        List.of(SemanticQuery.DimensionRef.of("area")),
                        null,
                        null,
                        new TimeSpec(
                                null,
                                null,
                                TimeSpec.TimeRange.relative("last_week", null),
                                List.of(),
                                null,
                                null),
                        List.of(),
                        100,
                        null);
        assertThat(fx.queries.execute(query, ModelingFixture.ADMIN).rows()).hasSize(3);
        assertThat(fx.queries.execute(query, ModelingFixture.SAM).rows())
                .singleElement()
                .satisfies(row -> assertThat(row).containsValue("华东"));
    }

    @Test
    void discoversOrderedForeignKeysAndKeepsCustomerRolesSeparate() {
        db.execute(
                "CREATE TABLE dim_customer (code INT, org INT, label VARCHAR(30), PRIMARY"
                        + " KEY(org,code))");
        db.execute(
                "CREATE TABLE fct_orders (line_id INT PRIMARY KEY, tenant_no INT, buyer INT,"
                    + " receiver INT, amount DECIMAL, dt DATE, CONSTRAINT fk_buy FOREIGN"
                    + " KEY(tenant_no,buyer) REFERENCES dim_customer(org,code),CONSTRAINT fk_ship"
                    + " FOREIGN KEY(tenant_no,receiver) REFERENCES dim_customer(org,code))");
        db.execute("INSERT INTO dim_customer VALUES (1,1,'a'),(1,2,'b'),(2,1,'c')");
        db.execute(
                "INSERT INTO fct_orders VALUES"
                        + " (1,1,1,2,100,CURRENT_DATE),(2,1,2,1,50,CURRENT_DATE)");
        var r = create("fct_orders");
        var a = plan(r);
        var edges = a.relations().stream().filter(x -> x.table().equals("dim_customer")).toList();
        assertThat(edges)
                .hasSize(2)
                .allMatch(e -> e.status().equals("READY") && e.basis().equals("数据库外键"));
        assertThat(edges)
                .anyMatch(e ->
                        e.keys()
                                .equals(
                                        List.of(
                                                new KeyPair("tenant_no", "org"),
                                                new KeyPair("buyer", "code"))));
        var d = apply(r, a, "join:" + edges.get(0).id(), "join:" + edges.get(1).id());
        assertThat(d.joins()).hasSize(2);
        assertThat(d.aliases()).doesNotHaveDuplicates();
        assertThat(d.fields().size()).isEqualTo(r.draft().fields().size() + 2);
    }

    @Test
    void unusualKeysPartialKeysAndSchemaFamilies() {
        db.execute("CREATE TABLE dim_customer(id INT PRIMARY KEY, label VARCHAR)");
        db.execute(
                "CREATE TABLE dim_product(org_id INT,product_id INT, label VARCHAR, PRIMARY"
                        + " KEY(org_id,product_id))");
        db.execute("CREATE TABLE dim_shop(shop_id VARCHAR PRIMARY KEY,label VARCHAR)");
        db.execute("CREATE TABLE new_dim_city(city_id INT PRIMARY KEY,label VARCHAR)");
        db.execute("CREATE TABLE dim_status(status INT PRIMARY KEY,label VARCHAR)");
        db.execute(
                "CREATE TABLE old_sales(customer_id INT,product_id INT,shop_id INT,city_id"
                        + " INT,status INT,amount DECIMAL,dt DATE)");
        db.execute("INSERT INTO dim_customer VALUES(1234,'customer')");
        db.execute("INSERT INTO old_sales VALUES(1234,2,3,4,1,10,CURRENT_DATE)");
        var r = create("old_sales");
        var a = plan(r);
        var customer = relation(a, "dim_customer");
        assertThat(customer.keys()).containsExactly(new KeyPair("customer_id", "id"));
        assertThat(customer.status()).isEqualTo("READY");
        assertThat(relation(a, "dim_product").reason()).contains("完整主键");
        assertThat(relation(a, "dim_shop").reason()).contains("类型不兼容");
        assertThat(relation(a, "dim_status").status()).isEqualTo("REVIEW");
        assertThat(a.relations()).noneMatch(x -> x.table().startsWith("new_"));
        db.execute("COMMENT ON COLUMN dim_customer.label IS '修改备注'");
        assertThatThrownBy(() -> apply(r, a, "join:" + customer.id()))
                .isInstanceOf(BiException.class);
    }

    @Test
    void entityTablesWithoutThePrefixKeepTheirRoles() {
        db.execute(
                "CREATE TABLE t_site(site_id INT PRIMARY KEY COMMENT '网点ID', site_name VARCHAR(20)"
                        + " COMMENT '网点名称', city VARCHAR(20) COMMENT '城市')");
        db.execute(
                "CREATE TABLE t_bill(bill_id INT PRIMARY KEY, from_site_id INT COMMENT '始发网点ID',"
                        + " to_site_id INT COMMENT '到达网点ID', amount DECIMAL, dt DATE)");
        db.execute("INSERT INTO t_site VALUES(1,'甲','上海'),(2,'乙','成都')");
        db.execute("INSERT INTO t_bill VALUES(1,1,2,10,CURRENT_DATE),(2,2,1,20,CURRENT_DATE)");
        var r = create("t_bill");
        var a = plan(r);
        var edges = a.relations().stream().filter(x -> x.table().equals("t_site")).toList();
        assertThat(edges).hasSize(2).allMatch(e -> e.status().equals("READY"));
        var d = apply(r, a, edges.stream().map(e -> "join:" + e.id()).toArray(String[]::new));
        assertThat(d.dimensions().stream().map(DatasetSpec.DimensionSpec::name))
                .contains("始发城市", "到达城市", "始发网点名称", "到达网点名称");

        db.execute("INSERT INTO t_bill VALUES(3,99,1,5,CURRENT_DATE)");
        assertThat(plan(create2("t_bill")).relations())
                .filteredOn(e -> e.keys().equals(List.of(new KeyPair("from_site_id", "site_id"))))
                .allMatch(e -> e.status().equals("REVIEW"));
    }

    private DatasetRecord create2(String table) {
        return fx.service.create(
                "acme",
                "sam",
                new ModelingService.CreateRequest(
                        "again_" + table, "再次建模", null, "trade", "warehouse", table));
    }

    @Test
    void questionsSuggestARelationOnlyToStewards() {
        db.execute(
                "CREATE TABLE shop(shop_id INT PRIMARY KEY, landlord VARCHAR(20) COMMENT '房东名称',"
                        + " phone VARCHAR(20) COMMENT '联系电话')");
        db.execute("COMMENT ON TABLE shop IS '门店资料'");
        db.execute(
                "CREATE TABLE rent(rent_id INT PRIMARY KEY, shop_id INT, amount DECIMAL, dt DATE)");
        db.execute("INSERT INTO shop VALUES(1,'张三','1')");
        db.execute("INSERT INTO rent VALUES(1,1,10,CURRENT_DATE)");
        var r = create("rent");
        var a = plan(r);
        var saved =
                fx.service.save(
                        "acme",
                        "sam",
                        r.key(),
                        apply(
                                r,
                                a,
                                a.metrics().stream()
                                        .map(m -> "metric:" + m.key())
                                        .toArray(String[]::new)),
                        r.version());
        fx.service.publish("acme", "sam", r.key(), saved.version());
        long version = fx.semantics.current().version();
        var hints = fx.service.relationHints(ModelingFixture.SAM, List.of(r.key()), "上月各房东的金额");
        assertThat(hints).containsExactly(new RelationHints.Hint("测试表", "门店资料", "房东名称"));
        assertThat(RelationHints.text(hints)).contains("门店资料", "核对并采用").doesNotContain("张三");
        assertThat(fx.service.relationHints(ModelingFixture.SAM, List.of(r.key()), "上月联系电话"))
                .isEmpty();
        var analyst = io.staffos.query.demo.DemoModel.analyst("a1", "华东");
        assertThat(fx.service.relationHints(analyst, List.of(r.key()), "上月各房东的金额")).isEmpty();
        assertThat(fx.semantics.current().version()).isEqualTo(version);
    }

    @Test
    void publishRechecksMissingKeysAndNulls() {
        var r = create("fct_traffic_di");
        var p = plan(r);
        var d =
                apply(
                        r,
                        p,
                        "join:" + relation(p, "dim_region").id(),
                        "metric:" + p.metrics().getFirst().key());
        var saved = fx.service.save("acme", "sam", r.key(), d, r.version());
        db.execute("UPDATE fct_traffic_di SET region_code=NULL WHERE channel='直播'");
        var incomplete =
                relation(
                        fx.service
                                .automatic(ModelingFixture.SAM, r.key(), r.draft(), saved.version())
                                .preview(ModelingFixture.SAM, saved.version()),
                        "dim_region");
        assertThat(incomplete.nullRows()).isPositive();
        assertThat(incomplete.status()).isEqualTo("REVIEW");
        assertThatThrownBy(() -> fx.service.publish("acme", "sam", r.key(), saved.version()))
                .isInstanceOf(BiException.class);
        db.execute("UPDATE fct_traffic_di SET region_code='unknown'");
        assertThat(fx.service.validate("acme", r.key(), null).publishable()).isFalse();
    }

    @Test
    void largeRelationNeedsExplicitReviewAndPublishingRechecksLiveRows() {
        var r = create("fct_traffic_di");
        var a = plan(r);
        var draft =
                apply(
                        r,
                        a,
                        "join:" + relation(a, "dim_region").id(),
                        "metric:" + a.metrics().getFirst().key());
        var saved = fx.service.save("acme", "sam", r.key(), draft, r.version());
        db.execute("INSERT INTO fct_traffic_di SELECT * FROM fct_traffic_di");
        db.execute("INSERT INTO fct_traffic_di SELECT * FROM fct_traffic_di");
        var admin = ModelingFixture.ADMIN;
        long version = saved.version();
        long rows = db.queryForObject("SELECT COUNT(*) FROM fct_traffic_di", Long.class);
        assertThat(rows).isGreaterThan(10000);
        assertThat(fx.service.validate("acme", r.key(), null).publishable()).isFalse();
        assertThatThrownBy(() -> fx.service.publish("acme", "sam", r.key(), version))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> fx.service.validate(ModelingFixture.SAM, r.key(), version, true))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> fx.service.publish(ModelingFixture.SAM, r.key(), version, true))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> fx.service.recheckRelations(admin, r.key(), version + 1, false))
                .isInstanceOf(BiException.class);
        var review = fx.service.validate(admin, r.key(), version, true);
        assertThat(review.publishable()).as(review.issues().toString()).isTrue();
        var audit = review.relationAudits().getFirst();
        assertThat(audit.status()).isEqualTo("PASSED");
        assertThat(audit.beforeRows()).isEqualTo(rows);
        assertThat(audit.afterRows()).isEqualTo(rows);
        assertThat(audit.beforeIdentities()).isNull();
        assertThat(audit.totals())
                .singleElement()
                .satisfies(t -> {
                    assertThat(new java.math.BigDecimal(t.before()))
                            .isEqualByComparingTo(
                                    db.queryForObject(
                                            "SELECT SUM(page_view) FROM fct_traffic_di",
                                            java.math.BigDecimal.class));
                    assertThat(t.after()).isEqualTo(t.before());
                });
        db.execute("INSERT INTO fct_traffic_di(region_code, page_view) VALUES('bad',10)");
        var failed = fx.service.recheckRelations(admin, r.key(), version, false).getFirst();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.unmatchedRows()).isOne();
        assertThat(failed.toString()).doesNotContain("bad");
        assertThatThrownBy(() -> fx.service.publish(admin, r.key(), version, true))
                .isInstanceOf(BiException.class);
        db.execute("DELETE FROM fct_traffic_di WHERE region_code='bad'");
        var published = fx.service.publish(admin, r.key(), version, true);
        assertThat(published.validation().relationAudits()).containsExactly(audit);
        long current = published.record().version();
        assertThat(fx.service.recheckRelations(admin, r.key(), current, true))
                .containsExactly(audit);
        db.execute("UPDATE fct_traffic_di SET region_code=null");
        var missing = fx.service.recheckRelations(admin, r.key(), current, true).getFirst();
        assertThat(missing.status()).isEqualTo("FAILED");
        assertThat(missing.nullRows()).isEqualTo(rows);
        db.execute("DELETE FROM fct_traffic_di");
        assertThat(fx.service.recheckRelations(admin, r.key(), current, true).getFirst().status())
                .isEqualTo("UNKNOWN");
    }

    @Test
    void automaticReviewRequiresCurrentCompositeKeysAndAdminClearance() {
        db.execute(
                "CREATE TABLE dim_stores(org INT, code INT, label VARCHAR(30), PRIMARY"
                        + " KEY(org,code))");
        db.execute(
                "CREATE TABLE fct_collections(org INT, line INT, shop INT, amount DECIMAL(12,2), dt"
                        + " DATE, PRIMARY KEY(org,line), CONSTRAINT fk_store FOREIGN KEY(org,shop)"
                        + " REFERENCES dim_stores(org,code))");
        db.execute("INSERT INTO dim_stores VALUES(1,1,'one'),(2,1,'two')");
        db.execute(
                "INSERT INTO fct_collections"
                        + " VALUES(1,1,1,120,CURRENT_DATE),(2,1,1,120,CURRENT_DATE)");
        var r = create("fct_collections");
        var a = plan(r);
        var draft = apply(r, a, "join:" + relation(a, "dim_stores").id());
        var saved = fx.service.save("acme", "sam", r.key(), draft, r.version());
        var admin = ModelingFixture.ADMIN;
        var restricted =
                new io.staffos.common.Scope(
                        "acme", "w", "low", admin.roles(), admin.attributes(), 1);
        assertThatThrownBy(() ->
                        fx.service.recheckRelations(restricted, r.key(), saved.version(), false))
                .isInstanceOf(BiException.class);
        var other =
                new io.staffos.common.Scope(
                        "other", "w", "other", admin.roles(), admin.attributes(), 3);
        assertThatThrownBy(
                        () -> fx.service.recheckRelations(other, r.key(), saved.version(), false))
                .isInstanceOf(BiException.class);
        var audit = fx.service.recheckRelations(admin, r.key(), saved.version(), false).getFirst();
        assertThat(audit.status()).isEqualTo("PASSED");
        assertThat(audit.beforeIdentities()).isEqualTo(2L);
        assertThat(audit.afterIdentities()).isEqualTo(2L);
        assertThat(audit.totals()).isEmpty();
        db.execute("ALTER TABLE fct_collections DROP CONSTRAINT fk_store");
        assertThat(
                        fx.service
                                .recheckRelations(admin, r.key(), saved.version(), false)
                                .getFirst()
                                .status())
                .isEqualTo("UNKNOWN");
    }

    @Test
    void emptyBaseAndTimeoutAreNeverProof() {
        db.execute("DELETE FROM fct_traffic_di");
        var r = create("fct_traffic_di");
        var a = plan(r);
        var region = relation(a, "dim_region");
        assertThat(region.status()).isEqualTo("REVIEW");
        assertThat(region.sampled()).isZero();
        assertThat(RelationFinder.quality(new JoinCheck(false, true, List.of(), 1, 1, "timeout")))
                .contains("未完成");
        assertThatThrownBy(() -> apply(r, a, "join:" + region.id()))
                .isInstanceOf(BiException.class);
    }

    @Test
    void repeatedCounterInCommentAndUnitCanBeCheckedAcrossDomains() {
        assertThat(ColumnComment.measure("藏品匣数（匣）").unit()).isEqualTo("匣");
        assertThat(ColumnComment.measure("运输筐数(筐)").unit()).isEqualTo("筐");
        assertThat(ColumnComment.measure("运输筐数(约)").unit()).isBlank();
        assertThat(ColumnComment.measure("技术指数(指)").unit()).isBlank();
        db.execute(
                "CREATE TABLE binding_log(activity_id VARCHAR PRIMARY KEY, happened_at DATE,"
                        + " volume_cnt INT, raw_value INT, duration_sec INT)");
        db.execute("COMMENT ON COLUMN binding_log.activity_id IS '装订单编号'");
        db.execute("COMMENT ON COLUMN binding_log.volume_cnt IS '装订卷数（卷）'");
        db.execute("COMMENT ON COLUMN binding_log.raw_value IS '装订函数（函）'");
        db.execute("COMMENT ON COLUMN binding_log.duration_sec IS '处理秒数（小时）'");
        var result = plan(create("binding_log"));
        assertThat(result.metrics()).anyMatch(m -> m.name().equals("装订函数") && m.unit().equals("函"));
        assertThat(result.metrics()).noneMatch(m -> m.name().contains("处理秒数"));
        assertThat(result.warnings()).anyMatch(w -> w.contains("处理秒数"));
    }

    @Test
    void pointsAndMinutesDependOnTheMeasureKind() {
        db.execute(
                "CREATE TABLE feedback_log(ticket_id VARCHAR PRIMARY KEY, happened_at DATE,"
                        + " rating INT, elapsed INT, incompatible_score INT, wrong_time INT)");
        db.execute("COMMENT ON COLUMN feedback_log.ticket_id IS '反馈单编号'");
        db.execute("COMMENT ON COLUMN feedback_log.rating IS '服务评分（分）'");
        db.execute("COMMENT ON COLUMN feedback_log.elapsed IS '办理耗时（分）'");
        db.execute("COMMENT ON COLUMN feedback_log.incompatible_score IS '审核评分（分钟）'");
        db.execute("COMMENT ON COLUMN feedback_log.wrong_time IS '处理秒数（分）'");
        var suggestions = plan(create("feedback_log")).metrics();
        assertThat(suggestions)
                .filteredOn(m -> m.name().contains("服务评分"))
                .singleElement()
                .satisfies(m -> {
                    assertThat(m.aggregation().function())
                            .isEqualTo(io.staffos.semantic.model.Enums.AggFunction.AVG);
                    assertThat(m.unit()).isEqualTo("分");
                });
        assertThat(suggestions).anyMatch(m -> m.name().equals("办理耗时") && m.unit().equals("分"));
        assertThat(suggestions)
                .noneMatch(m -> m.name().contains("审核评分") || m.name().contains("处理秒数"));
    }

    @Test
    void scoreScalesStayNonAdditiveAndRetainTheDeclaredUnit() {
        db.execute(
                "CREATE TABLE survey_log(ticket_id VARCHAR PRIMARY KEY, happened_at DATE,"
                    + " satisfaction DECIMAL, grade DECIMAL, points DECIMAL, fee DECIMAL, duration"
                    + " INT)");
        db.execute("COMMENT ON COLUMN survey_log.ticket_id IS '问卷编号'");
        db.execute("COMMENT ON COLUMN survey_log.satisfaction IS '服务满意度（%）'");
        db.execute("COMMENT ON COLUMN survey_log.grade IS '回访评分（％）'");
        db.execute("COMMENT ON COLUMN survey_log.points IS '复核得分（‰）'");
        db.execute("COMMENT ON COLUMN survey_log.fee IS '合计费用（%）'");
        db.execute("COMMENT ON COLUMN survey_log.duration IS '处理时间（％）'");
        var metrics = plan(create("survey_log")).metrics();
        assertThat(metrics)
                .filteredOn(m -> m.unit().matches("[%％‰]"))
                .allSatisfy(m -> {
                    assertThat(m.aggregation().function())
                            .isEqualTo(io.staffos.semantic.model.Enums.AggFunction.AVG);
                    assertThat(m.additivity()).isEqualTo(Additivity.NON_ADDITIVE);
                    assertThat(m.format()).isEqualTo("number");
                })
                .extracting(DatasetSpec.MetricSpec::name, DatasetSpec.MetricSpec::unit)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple("平均服务满意度", "%"),
                        org.assertj.core.api.Assertions.tuple("平均回访评分", "％"),
                        org.assertj.core.api.Assertions.tuple("平均复核得分", "‰"));
        assertThat(metrics).noneMatch(m -> m.name().contains("费用") || m.name().contains("处理时间"));
    }

    @Test
    void agesHaveTheirOwnUnitsAndNeverSuggestSumming() {
        db.execute(
                "CREATE TABLE intake_log(ticket_id VARCHAR PRIMARY KEY, happened_at DATE, first_age"
                        + " INT, second_age INT, third_age INT, wrong_age INT, wrong_score INT,"
                        + " wrong_amount INT)");
        db.execute("COMMENT ON COLUMN intake_log.ticket_id IS '登记单编号'");
        db.execute("COMMENT ON COLUMN intake_log.first_age IS '登记年龄（年）'");
        db.execute("COMMENT ON COLUMN intake_log.second_age IS '参与年龄（岁）'");
        db.execute("COMMENT ON COLUMN intake_log.third_age IS '入学年龄（周岁）'");
        db.execute("COMMENT ON COLUMN intake_log.wrong_age IS '错误年龄（分）'");
        db.execute("COMMENT ON COLUMN intake_log.wrong_score IS '服务评分（年）'");
        db.execute("COMMENT ON COLUMN intake_log.wrong_amount IS '交易金额（岁）'");
        var suggestions = plan(create("intake_log")).metrics();
        assertThat(suggestions)
                .filteredOn(m -> m.name().endsWith("年龄"))
                .allSatisfy(m -> {
                    assertThat(m.aggregation().function())
                            .isEqualTo(io.staffos.semantic.model.Enums.AggFunction.AVG);
                    assertThat(m.additivity()).isEqualTo(Additivity.NON_ADDITIVE);
                })
                .extracting(DatasetSpec.MetricSpec::name, DatasetSpec.MetricSpec::unit)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple("平均登记年龄", "年"),
                        org.assertj.core.api.Assertions.tuple("平均参与年龄", "岁"),
                        org.assertj.core.api.Assertions.tuple("平均入学年龄", "周岁"));
        assertThat(suggestions)
                .noneMatch(m -> m.name().contains("服务评分") || m.name().contains("交易金额"));
    }

    @Test
    void unitsKeepTheirScaleAndPhysicalDimension() {
        assertThat(UnitEvidence.same("公斤", "kg")).isTrue();
        assertThat(UnitEvidence.same("千克", "克")).isFalse();
        assertThat(UnitEvidence.same("元", "万元")).isFalse();
        assertThat(UnitEvidence.same("秒", "毫秒")).isFalse();
        assertThat(UnitEvidence.of("万元").matches("10000")).isTrue();
        assertThat(UnitEvidence.of("万元").matches("100")).isFalse();
        assertThat(UnitEvidence.conflicts("投入重量", "升")).isTrue();
        assertThat(UnitEvidence.conflicts("所占体积", "m³")).isFalse();
        assertThat(UnitEvidence.conflicts("实际里程", "千克")).isTrue();
        assertThat(UnitEvidence.conflicts("实际里程", "公里")).isFalse();
    }

    @Test
    void identicalPrimaryTermsRemainCandidatesOnIndependentSources() {
        for (String table : List.of("flow_left", "flow_right")) {
            db.execute("CREATE TABLE " + table + "(dt DATE, measured_value DECIMAL)");
            db.execute("COMMENT ON COLUMN " + table + ".measured_value IS '基准量（千克）'");
        }
        var first = create("flow_left");
        var original = plan(first);
        var primary = original.metrics().getFirst();
        var saved =
                fx.service.save(
                        "acme",
                        "sam",
                        first.key(),
                        apply(first, original, "metric:" + primary.key()),
                        0);
        fx.service.publish("acme", "sam", first.key(), saved.version());
        var second = create("flow_right");
        var qualified = plan(second).metrics().getFirst();
        assertThat(qualified.name()).isEqualTo(second.draft().name() + "·" + primary.name());
        assertThat(qualified.synonyms()).contains(primary.name());
        assertThat(qualified.key()).isNotEqualTo(primary.key());
    }

    @Test
    void commentsAndEditedUnitsMustAgreeBeforeAdoption() {
        db.execute(
                "CREATE TABLE receipt_journal(id INT PRIMARY KEY, entry_date DATE, net_value"
                        + " DECIMAL, gross_amount DECIMAL, corrected_amount DECIMAL)");
        db.execute("COMMENT ON COLUMN receipt_journal.net_value IS '结算收入（欧元）'");
        db.execute("COMMENT ON COLUMN receipt_journal.gross_amount IS '支付金额（万元）'");
        db.execute("COMMENT ON COLUMN receipt_journal.corrected_amount IS '调账支出（万元）'");
        var r = create("receipt_journal");
        var f = r.draft().field("net_value").orElseThrow();
        var inconsistent =
                r.draft()
                        .withField(
                                new DatasetSpec.FieldSpec(
                                        f.key(),
                                        f.alias(),
                                        f.column(),
                                        f.dataType(),
                                        f.role(),
                                        f.name(),
                                        "单位：元",
                                        f.sensitivity(),
                                        f.hidden(),
                                        f.dimension(),
                                        false,
                                        null));
        var advice =
                fx.service
                        .automatic(ModelingFixture.SAM, r.key(), inconsistent, 0)
                        .preview(ModelingFixture.SAM, 0);
        assertThat(advice.metrics()).noneMatch(m -> m.name().contains("结算收入"));
        // 已发布的成交指标将“支付金额”作为别名，新指标不得抢占。
        assertThat(advice.metrics()).noneMatch(m -> m.name().equals("支付金额"));
        assertThat(advice.metrics())
                .anyMatch(m -> m.name().equals("调账支出") && m.unit().equals("万元"));
        assertThat(advice.warnings()).anyMatch(s -> s.contains("已有名称或别名"));
        assertThat(advice.warnings()).anyMatch(s -> s.contains("结算收入"));
    }

    @Test
    void temporalTargetCannotBeAdoptedAsCurrentEvenWithUniqueObservedKeys() {
        db.execute(
                "CREATE TABLE dim_station(id INT PRIMARY KEY,label VARCHAR,effective_from DATE)");
        db.execute(
                "CREATE TABLE dispatch_item(id INT PRIMARY KEY,station_id INT REFERENCES"
                        + " dim_station(id),dt DATE)");
        db.execute("INSERT INTO dim_station VALUES(1,'北站',CURRENT_DATE)");
        db.execute("INSERT INTO dispatch_item VALUES(1,1,CURRENT_DATE)");
        var r = create("dispatch_item");
        var a = plan(r);
        var candidate = relation(a, "dim_station");
        assertThat(candidate.status()).isNotEqualTo("READY");
        assertThat(candidate.reason()).contains("有效期");
        assertThatThrownBy(() -> apply(r, a, "join:" + candidate.id()))
                .isInstanceOf(BiException.class);
    }

    @Test
    void physicalMeasuresAndAliasesAreStableAcrossFieldOrder() {
        db.execute(
                "CREATE TABLE weighing_log(note_id VARCHAR PRIMARY KEY,created_on DATE, first_mass"
                        + " DECIMAL, second_mass DECIMAL, measured DECIMAL, opaque DECIMAL)");
        db.execute("COMMENT ON COLUMN weighing_log.note_id IS '称重单编号'");
        db.execute("COMMENT ON COLUMN weighing_log.first_mass IS '交付重量（公斤）'");
        db.execute("COMMENT ON COLUMN weighing_log.second_mass IS '接收重量（公斤）'");
        db.execute("COMMENT ON COLUMN weighing_log.measured IS '净重（公斤）'");
        db.execute("COMMENT ON COLUMN weighing_log.opaque IS '无单位短名'");
        var r = create("weighing_log");
        var first = plan(r);
        assertThat(first.metrics())
                .noneMatch(m ->
                        m.synonyms().contains("重量")
                                || m.synonyms().stream().anyMatch(s -> s.startsWith("总")));
        assertThat(first.metrics()).anyMatch(m -> m.name().equals("净重") && m.unit().equals("公斤"));
        assertThat(first.metrics()).noneMatch(m -> m.name().contains("无单位短名"));
        var reversed = r.draft().withFields(r.draft().fields().reversed());
        var later =
                fx.service
                        .automatic(ModelingFixture.SAM, r.key(), reversed, r.version())
                        .preview(ModelingFixture.SAM, r.version());
        assertThat(later.metrics()).containsExactlyInAnyOrderElementsOf(first.metrics());
    }

    @Test
    void evenARecomputedStampCannotAuthorizeAnIncompletePrimaryKey() {
        db.execute(
                "CREATE TABLE multi_key(seq_id INT, tenant_id INT, dt DATE, qty INT, PRIMARY KEY"
                        + " (tenant_id,seq_id))");
        var record = create("multi_key");
        var advice = plan(record);
        var adopted = apply(record, advice, "grain");
        assertThat(adopted.grainEvidence().fields()).containsExactly("tenant_id", "seq_id");
        var source = fx.dataSources.get("acme", "warehouse");
        var table =
                fx.dataSources.tables("acme", "warehouse").stream()
                        .filter(t -> t.name().equals("multi_key"))
                        .findFirst()
                        .orElseThrow();
        var incomplete =
                GrainEvidence.capture(source, table, adopted, List.of("seq_id"), advice.kind());
        assertThat(incomplete.current(source, table, adopted)).isTrue();
        var edited = adopted.withGrainEvidence(incomplete);
        var saved = fx.service.save("acme", "sam", record.key(), edited, 0);
        var result = fx.service.publish("acme", "sam", record.key(), saved.version());
        assertThat(result.record().published().grainEvidence()).isNull();
        assertThat(result.validation().issues()).anyMatch(i -> i.message().contains("行身份依据"));
    }

    @Test
    void compositeObjectCannotBeCountedByOneOfItsKeys() {
        db.execute(
                "CREATE TABLE dim_people(org INT, code INT,label VARCHAR,PRIMARY KEY(org,code))");
        db.execute(
                "CREATE TABLE visit_line(record_id INT PRIMARY KEY,company_id INT,person_id INT,dt"
                        + " DATE, amount DECIMAL, FOREIGN KEY(company_id,person_id) REFERENCES"
                        + " dim_people(org,code))");
        db.execute("COMMENT ON COLUMN visit_line.person_id IS '会员编号'");
        db.execute("INSERT INTO dim_people VALUES (1,1,'A'), (2,1,'B')");
        db.execute("INSERT INTO visit_line VALUES (1,1,1,CURRENT_DATE,11),(2,2,1,CURRENT_DATE,7)");
        var advice = plan(create("visit_line"));
        assertThat(advice.metrics()).noneMatch(m -> m.name().equals("会员数"));
        assertThat(advice.warnings()).anyMatch(w -> w.contains("复合关联键"));
        assertThat(relation(advice, "dim_people").keys()).hasSize(2);
    }

    @Test
    void unitAwareObservationsAndMonetaryFlowsAreIndependentOfConnector() {
        db.execute(
                "CREATE TABLE work_log(job_id VARCHAR PRIMARY KEY, dt DATE, diameter DECIMAL,"
                        + " incoming DECIMAL, reserve DECIMAL)");
        db.execute("COMMENT ON COLUMN work_log.job_id IS '办理单编号'");
        db.execute("COMMENT ON COLUMN work_log.diameter IS '端口直径（mm）'");
        db.execute("COMMENT ON COLUMN work_log.incoming IS '结算佣金（元）'");
        db.execute("COMMENT ON COLUMN work_log.reserve IS '期末保证金（元）'");
        var advice = plan(create("work_log"));
        assertThat(advice.metrics())
                .anyMatch(m -> m.name().equals("平均端口直径") && m.unit().equals("毫米"))
                .noneMatch(m -> m.name().equals("端口直径") || m.name().contains("保证金"))
                .anyMatch(m -> m.name().equals("结算佣金") && m.unit().equals("元"));
        assertThat(UnitEvidence.same("毫米", "mm")).isTrue();
        assertThat(UnitEvidence.same("毫米", "厘米")).isFalse();
    }

    @Test
    void durationPerItemAndPerCycleAreNotElapsedTotals() {
        db.execute(
                "CREATE TABLE line_readings(entry_no VARCHAR PRIMARY KEY, dt DATE, time_per_unit"
                        + " DECIMAL, cycle_time DECIMAL, measured_hours DECIMAL, interval_avg"
                        + " DECIMAL)");
        db.execute("COMMENT ON COLUMN line_readings.entry_no IS '作业单编号'");
        db.execute("COMMENT ON COLUMN line_readings.time_per_unit IS '处理时长（分钟）'");
        db.execute("COMMENT ON COLUMN line_readings.cycle_time IS '运行节拍（秒）'");
        db.execute("COMMENT ON COLUMN line_readings.measured_hours IS '总运行时长（小时）'");
        db.execute("COMMENT ON COLUMN line_readings.interval_avg IS '平均每次用时（分钟）'");
        var r = create("line_readings");
        var a = plan(r);
        assertThat(a.metrics())
                .noneMatch(x ->
                        List.of("time_per_unit", "cycle_time", "interval_avg")
                                .contains(x.aggregation().field()));
        assertThat(a.metrics()).anyMatch(x -> x.name().equals("总运行时长") && x.unit().equals("小时"));
        assertThatThrownBy(() -> apply(r, a, "metric:" + r.key() + "_time_per_unit"))
                .isInstanceOf(BiException.class);
    }

    @Test
    void physicalPrimaryKeyAndDeclaredUnitsProvideReusableEvidence() {
        db.execute(
                "CREATE TABLE dispatch_log(ticket_id VARCHAR PRIMARY KEY, happened_at DATE,"
                    + " work_time INT, refund_amount DECIMAL, weight DECIMAL, unit_price DECIMAL)");
        db.execute("COMMENT ON COLUMN dispatch_log.ticket_id IS '派工单编号'");
        db.execute("COMMENT ON COLUMN dispatch_log.work_time IS '作业耗时（分钟）'");
        db.execute("COMMENT ON COLUMN dispatch_log.refund_amount IS '费用（分钟）'");
        db.execute("COMMENT ON COLUMN dispatch_log.weight IS '消耗重量（公斤）'");
        db.execute("COMMENT ON COLUMN dispatch_log.unit_price IS '采购单价（元）'");
        var result = plan(create("dispatch_log"));
        assertThat(result.metrics())
                .extracting(DatasetSpec.MetricSpec::name)
                .containsExactlyInAnyOrder("派工单数", "作业耗时", "平均作业耗时", "消耗重量", "平均消耗重量");
        assertThat(result.metrics()).allMatch(m -> m.fileEvidence() == null);
        assertThat(result.warnings()).anyMatch(s -> s.contains("费用"));
        assertThat(result.timeField()).isEqualTo("happened_at");
    }

    @Test
    void explicitClosingCountsNeedAnObjectDateGrainAndACompatiblePhysicalUnit() {
        db.execute(
                "CREATE TABLE depot_snap(depot_id INT, as_at DATE, full_bin INT, loose_bin INT,"
                    + " stock_on_hand_kg DECIMAL, start_qty INT, net_qty INT, ceiling INT, raw_qty"
                    + " INT, rate INT, PRIMARY KEY(depot_id,as_at))");
        db.execute("COMMENT ON COLUMN depot_snap.full_bin IS '期末整箱库存（箱）'");
        db.execute("COMMENT ON COLUMN depot_snap.loose_bin IS '期末散件数（件）'");
        db.execute("COMMENT ON COLUMN depot_snap.start_qty IS '期初库存量（件）'");
        db.execute("COMMENT ON COLUMN depot_snap.net_qty IS '期末库存变化量（件）'");
        db.execute("COMMENT ON COLUMN depot_snap.ceiling IS '最高库存数量（件）'");
        db.execute("COMMENT ON COLUMN depot_snap.raw_qty IS '期末库存量'");
        db.execute("COMMENT ON COLUMN depot_snap.rate IS '期末库存量（%）'");
        var a = plan(create("depot_snap"));
        assertThat(a.metrics())
                .extracting(m -> m.name() + m.unit())
                .containsExactlyInAnyOrder("期末整箱库存箱", "期末散件数件", "期末stock_on_hand千克");
        assertThat(a.metrics()).allMatch(m -> m.additivity() == Additivity.SEMI_ADDITIVE);
        db.execute(
                "CREATE TABLE depot_unverified(depot_id INT PRIMARY KEY, as_at DATE, full_bin"
                        + " INT)");
        db.execute("COMMENT ON COLUMN depot_unverified.full_bin IS '期末整箱库存（箱）'");
        assertThat(plan(create("depot_unverified")).metrics()).isEmpty();
        db.execute("CREATE TABLE depot_undated(bin_id INT PRIMARY KEY, bin_count INT)");
        db.execute("COMMENT ON COLUMN depot_undated.bin_count IS '期末整箱库存（箱）'");
        assertThat(plan(create("depot_undated")).metrics()).isEmpty();
    }

    @Test
    void quantityAbbreviationsCannotSetACountingUnit() {
        db.execute("CREATE TABLE source_snapshot(dt DATE,stock_qty INT)");
        var plan = plan(create("source_snapshot"));
        assertThat(plan.metrics()).isEmpty();
        assertThat(plan.warnings()).anyMatch(w -> w.contains("数量单位"));
    }

    @Test
    void inventoryOnlyOffersPeriodEnd() {
        var r = create("fct_inventory_di");
        var a = plan(r);
        assertThat(a.kind()).isEqualTo("快照表");
        assertThat(a.metrics())
                .singleElement()
                .satisfies(m -> assertThat(m.additivity()).isEqualTo(Additivity.SEMI_ADDITIVE));
    }

    @Test
    void translatedTermsDoNotOverrideManualDecisions() {
        db.execute(
                "CREATE TABLE fct_sample(dt DATE, online_sales_amount DECIMAL, shop_code VARCHAR,"
                        + " user_cnt INT, unit_price DECIMAL, contact_phone VARCHAR)");
        var r = create("fct_sample");
        var a = plan(r);
        assertThat(a.metrics())
                .singleElement()
                .satisfies(m -> {
                    assertThat(m.name()).isEqualTo("线上销售金额");
                    assertThat(m.unit()).isBlank();
                });
        var named =
                ModelConcepts.rename(
                        r.draft().field("online_sales_amount").orElseThrow(), "已核准销售汇总");
        var manual = r.draft().withField(named);
        var auto = fx.service.automatic(ModelingFixture.SAM, r.key(), manual, r.version());
        var again = auto.preview(ModelingFixture.SAM, r.version());
        assertThat(again.fields()).anyMatch(f -> f.name().equals("已核准销售汇总") && !f.rename());
        assertThatThrownBy(() ->
                        auto.apply(
                                ModelingFixture.SAM,
                                new Adoption(0, manual, a.signature(), List.of("grain"))))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> apply(r, a, "field:contact_phone"))
                .isInstanceOf(BiException.class);
    }

    @Test
    void historicalAndBridgeTablesAreNotSelectable() {
        db.execute("CREATE TABLE dim_city_history(city_id INT PRIMARY KEY,valid_to DATE)");
        db.execute("CREATE TABLE dim_shop_map(shop_id INT,product_id INT)");
        db.execute("CREATE TABLE fct_lines(city_id INT,shop_id INT,amount DECIMAL,dt DATE)");
        var r = create("fct_lines");
        var a = plan(r);
        assertThat(relation(a, "dim_city_history").reason()).contains("有效期");
        assertThat(relation(a, "dim_shop_map").reason()).contains("桥表");
        assertThat(a.relations()).noneMatch(x -> x.status().equals("READY"));
    }

    @Test
    void reusablePublishedRelationIsCheckedAgain() {
        var r = create("fct_traffic_di");
        var p = plan(r);
        var d =
                apply(
                        r,
                        p,
                        "join:" + relation(p, "dim_region").id(),
                        "metric:" + p.metrics().getFirst().key());
        var saved = fx.service.save("acme", "sam", r.key(), d, r.version());
        fx.service.publish("acme", "sam", r.key(), saved.version());
        var other =
                fx.service.create(
                        "acme",
                        "sam",
                        new ModelingService.CreateRequest(
                                "next_flow",
                                "另一个流量模型",
                                null,
                                "trade",
                                "warehouse",
                                "fct_traffic_di"));
        assertThat(relation(plan(other), "dim_region").basis()).isEqualTo("同域已发布模型");
        db.execute("UPDATE fct_traffic_di SET region_code='missing'");
        assertThat(relation(plan(other), "dim_region").status()).isEqualTo("REVIEW");
    }

    @Test
    void changesAndUnauthorizedDraftAreBlocked() {
        var r = create("fct_traffic_di");
        assertThatThrownBy(() ->
                        fx.service.automatic(
                                io.staffos.query.demo.DemoModel.admin("ada"),
                                r.key(),
                                r.draft(),
                                0))
                .isInstanceOf(BiException.class);
        db.execute("ALTER TABLE fct_traffic_di RENAME COLUMN page_view TO online_click_count");
        assertThatThrownBy(() -> plan(r)).isInstanceOf(BiException.class);
        fx.dataSources.sync("*", "warehouse");
        var refreshed = plan(r);
        assertThat(refreshed.warnings()).anyMatch(x -> x.contains("可能有列改名"));
        assertThat(refreshed.metrics()).isEmpty();
    }
}
