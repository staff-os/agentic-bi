package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.app.intelligence.BusinessExplorer.Browse;
import io.staffos.app.intelligence.BusinessExplorer.ObjectCard;
import io.staffos.app.intelligence.BusinessExplorer.PathCard;
import io.staffos.app.intelligence.BusinessExplorer.Term;
import io.staffos.app.intelligence.BusinessRouting.Result;
import io.staffos.common.BiException;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.OntologyAsset.Kind;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.SemanticModel;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BusinessRoutingTest {
    private static final Today CLOCK = () -> LocalDate.of(2026, 3, 1);
    private static final SemanticModel MODEL = DemoModel.load(CLOCK.today());
    private static final Ref PAYMENT = new Ref(Kind.EVENT, "payment", 1);
    private static final Ref CUSTOMER = new Ref(Kind.OBJECT, "customer", 2);
    private static final Term GROUP = new Term("area", "大区");
    private static final PathCard EVENT = path("归属历史", "AT_EVENT", "DATE");
    private static final PathCard OBSERVE = path("指定日", "AS_OF", "DATE");
    private static final Browse CATALOG = browse(false, EVENT, OBSERVE);

    private static PathCard path(String name, String mode, String precision) {
        return new PathCard(
                new Ref(Kind.RELATION, name, 2),
                PAYMENT,
                CUSTOMER,
                name,
                mode,
                precision,
                List.of(GROUP));
    }

    private static Browse browse(boolean direct, PathCard... paths) {
        var payment =
                new ObjectCard(
                        PAYMENT,
                        "收款明细",
                        "payment",
                        "一笔",
                        "交易日期",
                        List.of(new Term("gmv", "回款金额")),
                        direct ? List.of(GROUP) : List.of(),
                        List.of());
        var customer =
                new ObjectCard(
                        CUSTOMER, "客户", "client", "一人", "", List.of(), List.of(GROUP), List.of());
        return new Browse(List.of(payment, customer), List.of(paths));
    }

    private static Result probe(String text, Browse catalog) {
        return BusinessRouting.probe("sid", text, List.of("d"), catalog, MODEL, CLOCK);
    }

    @Test
    void directAndOrdinaryRequestsPassWithoutHistoricalAmbiguity() {
        assertThat(probe("上月各区域的回款金额是多少？", browse(true))).isNull();
        assertThat(probe("上月回款金额是多少", CATALOG)).isNull();
        assertThat(probe("按省份看上月回款金额", CATALOG)).isNull();
        assertThat(probe("上周按区域看订单数", CATALOG)).isNull();
        assertThat(probe("上月各区域的回款金额是多少？", browse(true, EVENT)).options())
                .extracting(BusinessRouting.Option::label)
                .containsExactly("按记录中的大区", "按发生时归属 · 归属历史");
    }

    @Test
    void askOnceAndKeepTheOriginalPeriod() {
        var card = probe("2026-01-01 至 2026-02-28 各区域的回款金额是多少？", CATALOG);
        assertThat(card.options()).hasSize(2);
        assertThat(card.selection()).isNull();
        assertThat(card.reply("换一个问题")).isNull();
        var selected = card.reply("按回款当天算。").selection();
        assertThat(selected.datasets()).containsExactly("d");
        assertThat(selected.groupKey()).isEqualTo("area");
        assertThat(selected.measures()).containsExactly(new BusinessQuery.Measure(PAYMENT, "gmv"));
        assertThat(selected.links()).containsExactly(EVENT.ref());
        assertThat(selected.asOf()).isNull();
        assertThat(selected.start()).isEqualTo("2026-01-01");
        assertThat(selected.end()).isEqualTo("2026-02-28");
        assertThat(card.select("o1").selection()).isEqualTo(selected);
        assertThatThrownBy(() -> card.select("outside")).isInstanceOf(BiException.class);
        var date = card.select("o2");
        assertThat(date.precision()).isEqualTo("DATE");
        var observed = date.asOf("2026-02-28").selection();
        assertThat(observed.asOf()).isEqualTo("2026-02-28");
        assertThat(observed.links()).containsExactly(OBSERVE.ref());
        assertThat(observed.start()).isEqualTo(selected.start());
        assertThat(observed.end()).isEqualTo(selected.end());
        assertThat(card.reply("按2026年2月28日的归属").selection()).isEqualTo(observed);
        assertThat(card.reply("按今天").selection().asOf()).isEqualTo("2026-03-01");
        assertThat(date.asOf("2026-02-29").selection()).isNull();
        assertThat(date.asOf("2026-02-28T23:00").selection()).isNull();
    }

    @Test
    void explicitRoleAndSourceOrTarget() {
        var card = probe("上月按回款发生时的客户所属区域统计回款金额", CATALOG);
        assertThat(card.selection().links()).containsExactly(EVENT.ref());
        assertThat(card.selection().start()).isEqualTo("2026-02-01");
        assertThat(card.selection().end()).isEqualTo("2026-02-28");
        var observed = probe("上月按2026-02-12的归属按区域看回款金额", CATALOG);
        assertThat(observed.selection().asOf()).isEqualTo("2026-02-12");
        assertThat(observed.selection().start()).isEqualTo("2026-02-01");
    }

    @Test
    void sameMetricOnTwoObjectsRequiresChoiceOfSource() {
        var other = new Ref(Kind.EVENT, "collection", 2);
        var second =
                new ObjectCard(
                        other,
                        "另一笔收款",
                        "collection",
                        "单笔",
                        "收款日",
                        List.of(new Term("gmv", "回款金额")),
                        List.of(),
                        List.of());
        var link =
                new PathCard(
                        new Ref(Kind.RELATION, "second", 1),
                        other,
                        CUSTOMER,
                        EVENT.label(),
                        "AT_EVENT",
                        "DATE",
                        List.of(GROUP));
        var catalog =
                new Browse(List.of(CATALOG.objects().getFirst(), second), List.of(EVENT, link));
        var card = probe("上月按发生时的区域看回款金额", catalog);
        assertThat(card.options()).hasSize(2);
        assertThat(card.select("o2").selection().measures())
                .containsExactly(new BusinessQuery.Measure(other, "gmv"));
        assertThat(card.select("o2").selection().links()).containsExactly(link.ref());
        assertThatThrownBy(() ->
                        ObjectQuestion.interpret(
                                "sid", "上月按发生时的区域看回款金额", List.of(), catalog, MODEL, CLOCK))
                .isInstanceOf(BiException.class);
    }

    @Test
    void shorthandRefersToTheRequestedMeasureOnly() {
        var card =
                new ObjectCard(
                        PAYMENT,
                        "来源",
                        "base",
                        "单笔",
                        "收款日",
                        List.of(new Term("gmv", "回款金额"), new Term("gmv", "到账额")),
                        List.of(),
                        List.of());
        var browse = new Browse(List.of(card), List.of(EVENT));
        var result = probe("上月按回款当天的区域看回款金额", browse);
        assertThat(result.selection().links()).containsExactly(EVENT.ref());
        assertThat(probe("上月按无关当天的区域看回款金额", browse).selection()).isNull();
    }

    @Test
    void periodMustBeExplicitAndUnique() {
        var missing = probe("按发生时的区域统计回款金额", CATALOG);
        assertThat(missing.precision()).isEqualTo("PERIOD");
        assertThat(missing.reply("上月").selection().start()).isEqualTo("2026-02-01");
        assertThat(missing.reply("2026-01-01 至 2026-02-28").selection().end())
                .isEqualTo("2026-02-28");
        assertThat(missing.reply("上月再加一周")).isNull();
    }

    @Test
    void neverChooseFirstOfTwoPathsOrInventAnInstant() {
        var other = path("渠道归属", "AT_EVENT", "DATE");
        var ask = probe("上月按发生时的区域看回款金额", browse(false, EVENT, other));
        assertThat(ask.options()).hasSize(2);
        assertThat(ask.reply("按发生时").selection()).isNull();
        assertThat(ask.select("o2").selection().links()).containsExactly(other.ref());
        var instant = probe("上月按指定日期的区域统计回款金额", browse(false, path("指定时点", "AS_OF", "TIMESTAMP")));
        assertThat(instant.precision()).isEqualTo("TIMESTAMP");
        assertThat(instant.asOf("2026-02-28").selection()).isNull();
        assertThat(instant.reply("2026-02-28 23:59").selection().asOf())
                .isEqualTo("2026-02-28T23:59");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "上月按发生时的区域看回款金额，不含华北", "上月按发生时的区域看回款金额前十",
                "上周上月按发生时的区域统计回款金额", "上月按出库时的区域统计回款金额",
                "上月按发生时的区域和省份看回款金额", "上月按2026-02-29的归属按区域看回款金额"
            })
    void incompleteOrUnsupportedNeverLeaksIntoOrdinaryExecution(String text) {
        var rejected = probe(text, CATALOG);
        assertThat(rejected).isNotNull();
        assertThat(rejected.options()).isEmpty();
        assertThat(rejected.selection()).isNull();
        assertThat(rejected.precision()).isNull();
    }

    @Test
    void noHistoryMustNotUseDirectFieldsForExplicitRoles() {
        var noHistory = probe("上月按发生时的区域统计回款金额", browse(true));
        assertThat(noHistory.prompt()).contains("无法核对");
        assertThat(noHistory.selection()).isNull();
        assertThat(noHistory.options()).isEmpty();
        assertThat(probe("上月按发生时的区域统计回款金额", new Browse(List.of(), List.of())).selection()).isNull();
        var card = probe("上月按区域看回款金额", CATALOG);
        assertThat(card.reply("按发生时，但排除退款").selection()).isNull();
    }
}
