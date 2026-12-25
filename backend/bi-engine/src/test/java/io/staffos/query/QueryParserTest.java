package io.staffos.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.protocol.QueryParser;
import io.staffos.query.protocol.SemanticQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QueryParserTest {
    private final QueryParser parser = new QueryParser();

    @Test
    void parsesTheFullProtocol() {
        SemanticQuery q =
                Q.of(
                        "{'metrics':[{'metric':'gmv','caliber':'gmv@v2','alias':'成交额'},'order_cnt'],'derived':[{'name':'aov','expr':'gmv"
                            + " / order_cnt'}],"
                            + "'dimensions':['area',{'dimension':'area','level':'province'}],"
                            + "'filters':{'and':[{'field':'channel','op':'in','value':['直播','搜索']},"
                            + "{'field':'pay_amount','op':'between','value':[1,100.5]}]},"
                            + "'having':{'field':'gmv','op':'gt','value':1000},"
                            + "'time':{'field':'dt','grain':'week','range':{'relative':'last_n_weeks','n':4},"
                            + "'compare':['wow','yoy'],'timezone':'Asia/Shanghai'},"
                            + "'order_by':[{'field':'gmv','desc':true}],'limit':50,"
                            + "'options':{'rollup':'total','cache':'bypass','timeout_ms':5000},"
                            + "'context':{'session':'ignored'}}");
        assertThat(q.metrics()).hasSize(2);
        assertThat(q.metrics().get(0).caliber()).isEqualTo("gmv@v2");
        assertThat(q.metrics().get(1).metric()).isEqualTo("order_cnt");
        assertThat(q.dimensions().get(1).level()).isEqualTo("province");
        assertThat(q.filters().leaves()).hasSize(2);
        assertThat(q.time().compare()).containsExactly("wow", "yoy");
        assertThat(q.orderBy().get(0).desc()).isTrue();
        assertThat(q.effectiveOptions().rollup()).isEqualTo("total");
        assertThat(q.effectiveOptions().timeoutMs()).isEqualTo(5000);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{'metrics':[]}",
                "{'metrics':['gmv'],'unknown':1}",
                "{'metrics':['gmv'],'filters':{'field':'area','op':'regex','value':'x'}}",
                "{'metrics':['gmv'],'filters':{'field':'area','op':'between','value':[1]}}",
                "{'metrics':['gmv'],'filters':{'field':'area','op':'in','value':'x'}}",
                "{'metrics':['gmv'],'time':{'grain':'hour'}}",
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_n_days'}}}",
                "{'metrics':['gmv'],'time':{'range':{'relative':'last_n_days','n':0}}}",
                "{'metrics':['gmv'],'time':{'compare':'qoq'}}",
                "{'metrics':['gmv'],'time':{'timezone':'Mars/Olympus'}}",
                "{'metrics':['gmv'],'options':{'rollup':'subtotal'}}",
                "{'metrics':['gmv'],'limit':0}",
            })
    void rejectsInvalidQueries(String query) {
        assertThatThrownBy(() -> Q.of(query))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_QUERY));
    }

    @Test
    void requiresTheProtocolVersion() {
        assertThatThrownBy(() -> parser.parse("{\"metrics\":[\"gmv\"]}"))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("version");
        assertThatThrownBy(() -> parser.parse("{\"version\":\"semq/v2\",\"metrics\":[\"gmv\"]}"))
                .hasMessageContaining("semq/v1");
        assertThatThrownBy(() -> parser.parse("{\"version\":\"sq/2\",\"metrics\":[\"gmv\"]}"))
                .hasMessageContaining("semq/v1");
    }

    @Test
    void readsQueriesSavedUnderTheFormerProtocolName() {
        String body =
                "\"metrics\":[\"gmv\"],\"dimensions\":[\"area\"],"
                        + "\"time\":{\"range\":{\"relative\":\"last_week\"}},\"limit\":5}";
        var saved = parser.parse("{\"version\":\"sq/1\"," + body);
        assertThat(saved).isEqualTo(parser.parse("{\"version\":\"semq/v1\"," + body));
        assertThat(saved.version()).isEqualTo("semq/v1");
        assertThatThrownBy(() ->
                        parser.parse(
                                "{\"version\":\"sq/1\",\"metrics\":[\"gmv\"],\"sql\":\"drop\"}"))
                .isInstanceOf(BiException.class);
    }

    @Test
    void rejectsMalformedJson() {
        assertThatThrownBy(() -> parser.parse("{not json"))
                .isInstanceOfSatisfying(
                        BiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_QUERY));
    }
}
