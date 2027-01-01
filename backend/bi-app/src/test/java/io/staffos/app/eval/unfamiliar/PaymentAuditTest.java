package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.agent.nlq.ConditionalQueries;
import io.staffos.agent.nlq.MultilingualQueries;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.Turn;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Context;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Observation;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Sample;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Split;
import io.staffos.app.eval.unfamiliar.ExperienceBaseline.Truth;
import io.staffos.app.eval.unfamiliar.NumberAudit.Order;
import io.staffos.app.eval.unfamiliar.NumberAudit.Reference;
import io.staffos.app.eval.unfamiliar.NumberAudit.Verdict;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.QueryService;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.protocol.SemanticQuery.Options;
import io.staffos.query.result.FreshnessLookup;
import io.staffos.query.result.QueryResult;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticModelLoader;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.json.JsonMapper;

/** 同一支付问题在不同原表上独立复算。参考 SQL 使用实际日期和原始列，不接收 SemQ 或编译结果。 */
class PaymentAuditTest {
    private static final Scope ADMIN =
            new Scope("t1", "w", "admin", Set.of(Scope.ADMIN), Map.of(), 3);
    private static final Scope READER =
            new Scope("t1", "w", "reader", Set.of("analyst"), Map.of("company", List.of("B")), 1);
    private static final List<String> COLUMNS = List.of("store_key", "paid_total");
    private static final String QUESTION =
            """
            {"version":"semq/v1","dataset":"payments","metrics":["paid_total"],
             "dimensions":["store_key"],"time":{"range":"last_month"},
             "filters":{"field":"paid_amount","op":"gt","value":100},
             "having":{"field":"paid_total","op":"gt","value":200},
             "order_by":[{"field":"paid_total","desc":true},{"field":"store_key","desc":false}]}
            """;
    private static final String REFERENCE =
            """
            select s.store_key, sum(p.amount) as paid_total
            from paid p join shops s on p.org=s.org and p.shop=s.shop
            where p.paid_on between date '2026-11-01' and date '2026-11-30' and p.amount>100
            group by s.store_key having sum(p.amount)>200
            order by paid_total desc, s.store_key
            """;

    private final SingleConnectionDataSource warehouse =
            new SingleConnectionDataSource(
                    "jdbc:h2:mem:;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", true);
    private final JdbcTemplate ledger = new JdbcTemplate(warehouse);
    private QueryService queries;
    private SemanticModel model;

    @BeforeEach
    void load() throws IOException {
        ledger.execute(
                "create table shops(org varchar, shop varchar, store_key varchar unique, primary"
                        + " key(org,shop))");
        ledger.execute("insert into shops values ('A','01','甲店'),('B','01','乙店'),('B','02','丙店')");
        ledger.execute(
                """
                create table paid(id int primary key,org varchar,shop varchar,amount decimal(18,2),
                paid_on date default date '2026-11-15',foreign key(org,shop) references shops(org,shop))
                """);
        ledger.execute(
                """
                insert into paid(id,org,shop,amount) values
                (1,'A','01',120), (2,'A','01',120), (3,'A','01',80), (4,'B','01',160),
                (5,'B','02',110), (6,'B','02',90), (7,'B','02',70)
                """);
        ledger.execute("create table refunds(id int, amount decimal(18,2))");
        ledger.execute("insert into refunds values (1,30),(1,10)");
        try (var source = getClass().getResourceAsStream("/eval/payment-audit.yaml")) {
            model = new SemanticModelLoader().load(List.of(source));
        }
        var zone = ZoneId.of("Asia/Shanghai");
        var clock = Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), zone);
        var limits = new QueryLimits(100, 1000, 1, Duration.ofSeconds(3), Duration.ofSeconds(30));
        queries =
                new QueryService(
                        new InMemorySemanticRepository(model),
                        new SemanticCompiler(
                                new PermissionEngine(), new TimeResolver(clock, zone, 1)),
                        new JdbcQueryExecutor(Map.of("ledger", warehouse)),
                        new ResultCache(clock, Duration.ofMinutes(1), 16),
                        new ResultStore(16),
                        limits,
                        ObservationRegistry.NOOP,
                        ignored -> ledgerSnapshot(),
                        FreshnessLookup.NONE);
    }

    // 仅在隔离库按稳定键扫描测试账本，不能把默认的小时级缓存版本当作数据快照。
    private String ledgerSnapshot() {
        return Hashing.sha256(
                ledger.queryForList("select * from shops order by org,shop").toString()
                        + ledger.queryForList("select * from paid order by id"));
    }

    @AfterEach
    void close() {
        warehouse.destroy();
    }

    private Reference reference(String sql, Order order) {
        var rows =
                ledger.query(
                        sql, (rs, index) -> List.<Object>of(rs.getString(1), rs.getBigDecimal(2)));
        return new Reference(COLUMNS, List.of("payments"), List.of("paid_total@v1"), order, rows);
    }

    private List<Map<String, Object>> full(QueryResult result, Scope who) {
        return queries.result(result.resultId(), who).rows();
    }

    private QueryResult check(Scope who, String sql) {
        var expected = reference(sql, Order.ORDERED);
        var result = queries.answer(queries.parser().parse(QUESTION), who).result();
        assertThat(NumberAudit.check(expected, result, full(result, who)))
                .isEqualTo(Verdict.VERIFIED);
        return result;
    }

    @Test
    void independentlyRejectsFourPlausibleButIncorrectComputations() {
        var expected = reference(REFERENCE, Order.ORDERED);
        assertThat(expected.rows()).containsExactly(List.of("甲店", new BigDecimal("240.00")));
        var mistakes =
                List.of(
                        REFERENCE.replace("p.org=s.org and ", ""),
                        REFERENCE.replace(" and p.amount>100", ""),
                        REFERENCE.replace("where", "left join refunds r on p.id=r.id where"),
                        REFERENCE.replace("sum(p.amount)", "sum(distinct p.amount)"));
        List<List<List<Object>>> wrongRows =
                List.of(
                        List.of(List.of("甲店", 400), List.of("乙店", 400)),
                        List.of(List.of("甲店", 320), List.of("丙店", 270)),
                        List.of(List.of("甲店", 360)),
                        List.of());
        for (int i = 0; i < mistakes.size(); i++) {
            var rows = ledger.queryForList(mistakes.get(i));
            assertThat(BindingAudit.sameRows(wrongRows.get(i), COLUMNS, rows)).isTrue();
            assertThat(NumberAudit.compare(expected, COLUMNS, rows)).isEqualTo(Verdict.WRONG_ROWS);
        }
        check(ADMIN, REFERENCE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "insert into paid(id,org,shop,amount) values (8,'A','01',120)",
                "insert into paid(id,org,shop,amount) values (8,'A','01',100)",
                "update paid set amount=200 where id=4",
                "update paid set amount=200.01 where id=4",
                "insert into refunds values (1,20)",
                "insert into paid values (8,'A','01',150,date '2026-12-01')",
                "delete from paid where id=2",
                "update paid set amount=null where id=2",
                "delete from paid"
            })
    void recomputesAfterOneChangeToTheLedger(String change) {
        ledger.execute(change);
        check(ADMIN, REFERENCE);
    }

    @ParameterizedTest
    @ValueSource(ints = {160, 210})
    void checksSeparateAuthorizedLedgersEvenWhenTheUnrestrictedAnswerIsCached(int amount) {
        ledger.update("update paid set amount=? where id=4", amount);
        var scoped = REFERENCE.replace("where", "where p.org='B' and");
        check(ADMIN, REFERENCE);
        assertThat(check(READER, scoped).rowCount()).isEqualTo(amount > 200 ? 1 : 0);
    }

    @Test
    void rejectsIncompletePreviewAndLimitAndMismatchedBindings() {
        ledger.execute("update paid set amount=200.01 where id=4");
        var result = check(ADMIN, REFERENCE);
        var expected = reference(REFERENCE, Order.ORDERED);
        assertThat(result.rows()).hasSize(1);
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(NumberAudit.check(expected, result, result.rows()))
                .isEqualTo(Verdict.INCOMPLETE);
        var all = full(result, ADMIN);
        assertThat(NumberAudit.check(null, result, all)).isEqualTo(Verdict.NO_REFERENCE);
        var other =
                new Reference(
                        COLUMNS,
                        List.of("other"),
                        expected.calibers(),
                        Order.ORDERED,
                        expected.rows());
        assertThat(NumberAudit.check(other, result, all)).isEqualTo(Verdict.WRONG_SOURCE);
        var newer =
                new Reference(
                        COLUMNS,
                        expected.datasets(),
                        List.of("paid_total@v2"),
                        Order.ORDERED,
                        expected.rows());
        assertThat(NumberAudit.check(newer, result, all)).isEqualTo(Verdict.WRONG_CALIBER);
        var limited = queries.execute(queries.parser().parse(QUESTION).withLimit(2), ADMIN);
        assertThat(NumberAudit.check(expected, limited, full(limited, ADMIN)))
                .isEqualTo(Verdict.INCOMPLETE);
    }

    @Test
    void frozenLedgerDetectsMissingConditionsEvenIfNoNumberChanges() throws IOException {
        // 删除低于门槛的交易，错误地漏掉筛选时仍可得到同一数字。
        ledger.execute("delete from paid where amount <= 100");
        var request = queries.parser().parse(QUESTION);
        var context =
                new Context(
                        "payment-audit-v1",
                        "direct-semq",
                        "2026-12-15T00:00:00Z[Asia/Shanghai]",
                        queries.currentDataVersion("ledger"),
                        queries.accessFingerprint(ADMIN),
                        model.version());
        var compiled = queries.compile(request, ADMIN);
        var truth =
                new Truth(
                        reference(REFERENCE, Order.ORDERED),
                        compiled.fingerprint(),
                        compiled.sqlHash(),
                        List.of("", "元"),
                        List.of("paid_total", "store_key"));
        var baseline =
                new ExperienceBaseline(
                        context,
                        List.of(
                                new Sample(
                                        "case",
                                        Split.ACCEPTANCE,
                                        "sales",
                                        "root",
                                        "batch",
                                        truth)));
        var result = queries.execute(request, ADMIN);
        var missing = queries.execute(request.edit().filters(null).build(), ADMIN);
        var correct = new Observation(result, full(result, ADMIN));
        var wrong = new Observation(missing, full(missing, ADMIN));
        assertThat(correct.rows()).isNotEmpty().isEqualTo(wrong.rows());
        var before = baseline.score(context, Map.of("case", correct));
        var after = baseline.score(context, Map.of("case", wrong));
        assertThat(after.digest()).isEqualTo(before.digest());
        assertThat(before.counts()).isEqualTo(Map.of(Verdict.VERIFIED, 1));
        assertThat(after.counts()).isEqualTo(Map.of(Verdict.WRONG_CONDITIONS, 1));
        // 当前账本没有空值。强加填充值仍应视为修改了用户要求。
        var options = new Options("none", 0.0, "prefer", null);
        var filled = queries.execute(request.edit().options(options).build(), ADMIN);
        var altered = new Observation(filled, full(filled, ADMIN));
        assertThat(NumberAudit.check(truth.ledger(), filled, altered.rows()))
                .isEqualTo(Verdict.VERIFIED);
        var changedOptions = baseline.score(context, Map.of("case", altered));
        assertThat(changedOptions.counts()).isEqualTo(Map.of(Verdict.WRONG_CONDITIONS, 1));
        ledger.execute("insert into paid values (8,'A','01',150,date '2026-12-01')");
        var drift = queries.execute(request, ADMIN);
        var stale = new Observation(drift, full(drift, ADMIN));
        assertThat(stale.rows()).isEqualTo(correct.rows());
        var expired = baseline.score(context, Map.of("case", stale));
        assertThat(expired.counts()).isEqualTo(Map.of(Verdict.STALE_CONTEXT, 1));
        ledger.execute("update paid set amount = 150 where id = 1");
        var changed = queries.execute(request, ADMIN);
        var changedRows = new Observation(changed, full(changed, ADMIN));
        assertThat(changedRows.rows()).isNotEqualTo(correct.rows());
        var staleRows = baseline.score(context, Map.of("case", changedRows));
        assertThat(staleRows.counts()).isEqualTo(Map.of(Verdict.STALE_CONTEXT, 1));
        var dir = Files.createDirectories(Path.of("target", "question-eval"));
        var summary =
                Map.of(
                        "baseline",
                        before,
                        "missingFilter",
                        after,
                        "changedData",
                        expired,
                        "changedOptions",
                        changedOptions,
                        "changedDataAndRows",
                        staleRows);
        Files.writeString(
                dir.resolve("experience-ledger.json"),
                JsonMapper.builder().build().writeValueAsString(summary) + "\n");
    }

    @Test
    void verifiesParsedThresholdsAgainstTheSameIndependentLedger() {
        var expected = reference(REFERENCE, Order.MULTISET);
        var parsed =
                ConditionalQueries.parse(
                        "last month paid_total by store_key where paid_total > 100 having"
                                + " sum(paid_total) > 200",
                        model,
                        ADMIN,
                        Turn.NEW,
                        queries,
                        MultilingualQueries.Mode.ACTIVE);
        assertThat(parsed).isInstanceOf(ParseOutcome.Understood.class);
        var result = queries.answer(((ParseOutcome.Understood) parsed).query(), ADMIN).result();
        assertThat(NumberAudit.check(expected, result, full(result, ADMIN)))
                .isEqualTo(Verdict.VERIFIED);
    }
}
