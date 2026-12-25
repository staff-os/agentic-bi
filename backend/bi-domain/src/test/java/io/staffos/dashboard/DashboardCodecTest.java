package io.staffos.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Filters;
import io.staffos.dashboard.DashboardSpec.TimeFilter;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class DashboardCodecTest {
    private static final String BAR_QUERY =
            "{'metrics':['gmv'],'dimensions':['area'],'time':{'range':{'relative':'last_week'}}}";
    final DashboardFixture fx = new DashboardFixture();
    final DashboardCodec codec = new DashboardCodec(fx.queries.parser());

    @Test
    void roundTripsThroughTheQueryParser() {
        DashboardSpec spec =
                new DashboardSpec(
                        "经营周报",
                        "说明",
                        new Filters(
                                new TimeFilter(
                                        new TimeRange(
                                                null,
                                                null,
                                                LocalDate.of(2026, 12, 1),
                                                LocalDate.of(2026, 12, 7))),
                                List.of(new DimensionFilter("area", List.of("华东")))),
                        List.of(
                                fx.widget(
                                        "w1",
                                        "bar",
                                        "{'metrics':[{'metric':'gmv','alias':'g'}],'dimensions':['channel'],"
                                            + "'filters':{'and':[{'field':'area','op':'in','value':['华东','华南']},"
                                            + "{'field':'channel','op':'ne','value':'线下'}]},"
                                            + "'time':{'range':{'relative':'last_n_days','n':7},'compare':['wow']},"
                                            + "'order_by':[{'field':'g','desc':true}],'limit':10}"),
                                DashboardFixture.text("t1", "T+1")));
        String json = codec.write(spec);
        assertThat(json).doesNotContain("\"leaf\"").contains("\"order_by\"");
        assertThat(codec.read(json)).isEqualTo(spec);
    }

    @Test
    void rejectsUnknownKeysAndBadQueries() {
        assertThatThrownBy(() -> codec.read("{\"title\":\"x\",\"owner\":\"me\"}"))
                .hasMessageContaining("不支持字段 owner");
        assertThatThrownBy(() ->
                        codec.read(
                                "{\"title\":\"x\",\"widgets\":[{\"id\":\"w\",\"kind\":\"kpi\",\"query\":{\"sql\":\"drop\"}}]}"))
                .hasMessageContaining("组件查询不正确");
        assertThatThrownBy(() -> codec.read("not json")).hasMessageContaining("JSON");
        assertThatThrownBy(() -> codec.read("{\"title\":1}")).hasMessageContaining("必须是文本");
        assertThatThrownBy(() ->
                        codec.read(
                                "{\"title\":\"x\",\"widgets\":[{\"id\":\"w\",\"kind\":\"text\",\"layout\":{\"w\":\"6\",\"h\":\"S\"}}]}"))
                .hasMessageContaining("宽度");
    }

    @Test
    void readsFilterState() {
        FilterState s =
                codec.state(
                        codec.tree(
                                "{\"time\":{\"relative\":\"last_n_days\",\"n\":7},\"dimensions\":{\"area\":[\"华东\"]},"
                                    + "\"linkage\":{\"channel\":[\"直播\"]},\"refresh\":true}"));
        assertThat(s.time()).isEqualTo(new TimeRange("last_n_days", 7, null, null));
        assertThat(s.dimensions()).containsEntry("area", List.of("华东"));
        assertThat(s.linkage()).containsEntry("channel", List.of("直播"));
        assertThat(s.refresh()).isTrue();
        assertThat(s.draft()).isFalse();
        assertThat(codec.state(null)).isEqualTo(FilterState.NONE);
        assertThatThrownBy(() -> codec.state(codec.tree("{\"dimensions\":{\"area\":[1]}}")))
                .hasMessageContaining("文本");
        assertThatThrownBy(() -> codec.state(codec.tree("{\"time\":{\"start\":\"12/01\"}}")))
                .hasMessageContaining("yyyy-MM-dd");
        assertThatThrownBy(() -> codec.state(codec.tree("{\"refresh\":\"yes\"}")))
                .hasMessageContaining("true 或 false");
    }

    @Test
    void gridCoordinatesSurviveAndCollisionsStayOnOneTab() {
        String widget =
                "{'id':'k','kind':'text','text':'交易','layout':{'w':5,'h':'M','box':{'x':2,'y':1,'rows':6},'page':'概览'}}";
        String raw =
                ("{'title':'月报','widgets':["
                                + widget
                                + ","
                                + widget.replace("'k'", "'z'").replace("概览", "明细")
                                + "]}")
                        .replace('\'', '"');
        var spec = codec.read(raw);
        DashboardRules.validate(spec, fx.semantics.current());
        assertThat(codec.read(codec.write(spec))).isEqualTo(spec);
        assertThatThrownBy(() ->
                        DashboardRules.validate(
                                codec.read(raw.replace("明细", "概览")), fx.semantics.current()))
                .hasMessageContaining("重叠");
        assertThatThrownBy(() ->
                        DashboardRules.validate(
                                codec.read(raw.replace("\"x\":2", "\"x\":8")),
                                fx.semantics.current()))
                .hasMessageContaining("画布");
    }

    @Test
    void calculationsRoundTripAndPlainWidgetsStayUnchanged() {
        String raw =
                "{'title':'占比','widgets':[{'id':'w1','kind':'table','title':'明细',"
                    + "'query':{'version':'semq/v1','metrics':['gmv'],'dimensions':['area'],"
                    + "'time':{'range':{'relative':'last_week'}},'limit':500},"
                    + "'calculations':[{'label':'占比','metric':'gmv','op':'share','by':[]},"
                    + "{'label':'均值','metric':'gmv','op':'moving','by':['area'],'window':2}]}]}";
        var spec = codec.read(raw.replace('\'', '"'));
        assertThat(spec.widgets().getFirst().calculations())
                .containsExactly(
                        new Calculation("占比", "gmv", "share", List.of(), null),
                        new Calculation("均值", "gmv", "moving", List.of("area"), 2));
        DashboardRules.validate(spec, fx.semantics.current());
        assertThat(codec.read(codec.write(spec))).isEqualTo(spec);

        var plain =
                new DashboardSpec(
                        "x", "", Filters.NONE, List.of(fx.widget("w1", "bar", BAR_QUERY)));
        assertThat(codec.write(plain)).doesNotContain("calculations");

        for (String bad :
                List.of(
                        raw.replace("'window':2", "'window':'2'"),
                        raw.replace("'op':'share'", "'op':'share','sql':'1'"),
                        raw.replace("'by':['area']", "'by':'area'"))) {
            assertThatThrownBy(() -> codec.read(bad.replace('\'', '"')))
                    .hasMessageContaining(bad.contains("sql") ? "不支持字段 sql" : "必须是");
        }
    }
}
