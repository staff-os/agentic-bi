package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.intelligence.OntologyGovernance;
import io.staffos.app.intelligence.OntologyGovernance.OntologyEdit;
import io.staffos.app.store.SharedSemantics;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.OntologyAsset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:ontologyApi;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            "BI_NEO4J_URL=",
            "BI_PGVECTOR_ENABLED=false"
        })
class OntologyApiTest extends IsolatedApiTestSupport {
    static final String ROOT = "/api/v1/ontology";
    static final String DRAFTS = ROOT + "/drafts";
    static final String CATALOG = ROOT + "/catalog";
    @Autowired JsonMapper mapper;
    @Autowired JdbcClient jdbc;
    @Autowired OntologyGovernance service;
    @Autowired SharedSemantics semantics;
    @Autowired TransactionTemplate tx;

    private static String object(String key) {
        return """
        {"id":"foreign","revision":999,"kind":"OBJECT","key":"%s","label":"交易汇总",
         "domain":"trade","stewardRef":"sam","dataset":"ds_trade",
         "identityFields":["province","channel","dt"],"grain":"省份与渠道每日",
         "properties":[{"id":"amount","field":"pay_amount","semanticType":"MEASURE","role":"付款金额","unit":"CNY"}],
         "metricRefs":["gmv"]}
        """
                .formatted(key);
    }

    private JsonNode create(String token, String definition) throws Exception {
        return mapper.readTree(
                mvc.perform(json(post(DRAFTS), token, "{\"definition\":" + definition + "}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
    }

    private static String action(String id, String op) {
        return ROOT + "/bundles/" + id + "/" + op;
    }

    private JsonNode step(String token, String id, String op, long rev) throws Exception {
        return mapper.readTree(
                mvc.perform(
                                json(
                                        post(action(id, op)),
                                        token,
                                        "{\"expectedRev\":" + rev + ",\"approved\":true}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
    }

    private String approve(String sam, String ada, String definition) throws Exception {
        JsonNode draft = create(sam, definition);
        String id = draft.path("id").asString();
        assertThat(id).isNotEqualTo("foreign");
        assertThat(draft.at("/definition/revision").asLong()).isOne();
        step(sam, id, "validate", 1);
        step(sam, id, "submit", 2);
        mvc.perform(json(post(action(id, "review")), sam, q("{'expectedRev':3,'approved':true}")))
                .andExpect(status().isForbidden());
        mvc.perform(json(post(action(id, "publish")), ada, q("{'expectedRev':3}")))
                .andExpect(status().isConflict());
        assertThat(step(ada, id, "review", 3).path("state").asString()).isEqualTo("APPROVED");
        return id;
    }

    @Test
    void publishesObjectsEventsAndRelationsWithoutSwitchingOldReferences() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        mvc.perform(as(get(CATALOG), token("alice"))).andExpect(status().isForbidden());
        String id = approve(sam, ada, object("trade_day"));
        assertThat(semantics.current(DemoModel.steward("sam")).ontologyAsset(id)).isEmpty();
        assertThat(step(ada, id, "publish", 4).path("state").asString()).isEqualTo("PUBLISHED");
        mvc.perform(json(post(action(id, "publish")), ada, q("{'expectedRev':4}")))
                .andExpect(status().isConflict());
        String ref = "{\"kind\":\"OBJECT\",\"id\":\"" + id + "\",\"revision\":1}";
        String event =
                object("trade_event")
                        .replace("\"OBJECT\"", "\"EVENT\"")
                        .replace(
                                "\"metricRefs\"",
                                "\"occurredAt\":\"dt\",\"subjects\":[" + ref + "],\"metricRefs\"");
        String eventId = approve(sam, ada, event);
        step(ada, eventId, "publish", 4);
        String relation =
                """
                {"id":"","revision":0,"kind":"RELATION","key":"event_day","label":"交易所属日","stewardRef":"sam","domain":"trade",
                 "relation":{"source":{"kind":"EVENT","id":"%s","revision":1},"target":%s,
                 "cardinality":"MANY_TO_ONE","optional":false,"timeBinding":{"mode":"STATIC"},
                 "keyPairs":[{"from":"province","to":"province"},{"from":"channel","to":"channel"},{"from":"dt","to":"dt"}]}}
                """
                        .formatted(eventId, ref);
        String relationId = approve(sam, ada, relation);
        step(ada, relationId, "publish", 4);
        var catalog = mapper.readTree(body(as(get(CATALOG), sam)));
        assertThat(catalog.path("assets").toString())
                .contains(id, eventId, relationId)
                .doesNotContain("fct_trade_di");
        assertThat(semantics.forTenant("another").ontologyAsset(id)).isEmpty();
        var low = new Scope("t1", "w1", "low", Set.of(Scope.DATA_STEWARD, "analyst"), Map.of(), 0);
        assertThat(service.catalog(low).assets())
                .noneMatch(a ->
                        a.id().equals(id) || a.id().equals(eventId) || a.id().equals(relationId));
        String update =
                "{\"expectedRev\":5,\"definition\":"
                        + object("trade_day").replace("交易汇总", "新版汇总")
                        + "}";
        mvc.perform(json(put(DRAFTS + "/" + id), sam, update)).andExpect(status().isOk());
        mvc.perform(json(post(action(id, "validate")), sam, q("{'expectedRev':6}")))
                .andExpect(status().isConflict());
        assertThat(semantics.forTenant("t1").ontologyAsset(id).orElseThrow().label())
                .isEqualTo("交易汇总");
        String path = ROOT + "/assets/" + id;
        assertThat(mapper.readTree(body(as(get(path), sam))).path("label").asString())
                .isEqualTo("交易汇总");
        assertThat(mapper.readTree(body(as(get(path + "?rev=2"), sam))).path("label").asString())
                .isEqualTo("新版汇总");
        mvc.perform(as(get(path + "?rev=3"), sam)).andExpect(status().isNotFound());
        assertThatThrownBy(() -> service.asset(low, id, 1L)).isInstanceOf(BiException.class);
    }

    @Test
    void rejectedDraftCanBeCorrectedButCannotBypassReview() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String id = create(sam, object("rejected_trade")).path("id").asString();
        step(sam, id, "validate", 1);
        step(sam, id, "submit", 2);
        mvc.perform(json(post(action(id, "review")), ada, q("{'expectedRev':3}")))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post(action(id, "review")), ada, q("{'expectedRev':3,'approved':false}")))
                .andExpect(status().isOk());
        mvc.perform(json(post(action(id, "publish")), ada, q("{'expectedRev':4}")))
                .andExpect(status().isConflict());
        String corrected = "{\"expectedRev\":4,\"definition\":" + object("rejected_trade") + "}";
        mvc.perform(json(put(DRAFTS + "/" + id), sam, corrected)).andExpect(status().isOk());
        mvc.perform(json(put(DRAFTS + "/" + id), sam, corrected)).andExpect(status().isConflict());
        assertThat(step(sam, id, "validate", 5).at("/definition/revision").asLong()).isEqualTo(2);
    }

    @Test
    void metadataAdviceNeverPublishesOrAcceptsStaleSelections() throws Exception {
        String sam = token("sam");
        String from = ROOT + "/datasets/ds_trade";
        var suggestions = mapper.readTree(body(as(post(from + "/suggestions"), sam)));
        String candidate = suggestions.get(0).path("candidateId").asString();
        String select =
                mapper.writeValueAsString(
                        Map.of("expectedRev", 0, "candidateId", candidate, "confirmed", true));
        mvc.perform(json(post(from + "/adopt"), token("alice"), select))
                .andExpect(status().isForbidden());
        var draft =
                mapper.readTree(
                                mvc.perform(json(post(from + "/adopt"), sam, select))
                                        .andExpect(status().isOk())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("draft");
        String id = draft.path("id").asString();
        assertThat(semantics.forTenant("t1").ontologyAsset(id)).isEmpty();
        var rows =
                mapper.readTree(
                        body(json(post(DRAFTS + "/" + id + "/suggestions"), sam, q("{'rev':1}"))));
        assertThat(rows.toString()).doesNotContain("top_buyer_phone", "fct_trade_di", "r.province");
        String property = "";
        String metric = "";
        for (var row : rows) {
            if ("pay_amount".equals(row.path("key").asString())) {
                if ("PROPERTY".equals(row.path("kind").asString())) {
                    property = row.path("candidateId").asString();
                }
                if ("METRIC".equals(row.path("kind").asString())) {
                    metric = row.path("candidateId").asString();
                }
            }
        }
        assertThat(metric).isNotBlank();
        assertThat(property).isNotBlank();
        var adopt = post(DRAFTS + "/" + id + "/adopt");
        String propose =
                mapper.writeValueAsString(
                        Map.of(
                                "expectedRev",
                                1,
                                "candidateId",
                                metric,
                                "confirmed",
                                true,
                                "label",
                                "按对象汇总实付",
                                "unit",
                                "CNY",
                                "key",
                                "object_paid"));
        mvc.perform(json(adopt, sam, propose)).andExpect(status().isOk());
        assertThat(semantics.forTenant("t1").metric("object_paid")).isEmpty();
        String change =
                mapper.writeValueAsString(
                        Map.of(
                                "expectedRev",
                                1,
                                "candidateId",
                                property,
                                "confirmed",
                                true,
                                "label",
                                "到账金额",
                                "unit",
                                "CNY"));
        mvc.perform(json(post(DRAFTS + "/" + id + "/adopt"), sam, change))
                .andExpect(status().isOk());
        mvc.perform(json(post(DRAFTS + "/" + id + "/adopt"), sam, change))
                .andExpect(status().isConflict());
        assertThat(semantics.forTenant("t1").ontologyAsset(id)).isEmpty();
    }

    @Test
    void objectQuestionUsesOneSessionAndAOneTimeTicket() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String alice = token("alice");
        String id = approve(sam, ada, object("trade_selection").replace("交易汇总", "渠道日交易"));
        step(ada, id, "publish", 4);
        mvc.perform(json(put(ROOT + "/mode"), ada, q("{'expectedRev':0,'mode':'ACTIVE'}")))
                .andExpect(status().isOk());
        String read = ROOT + "/explore";
        String restricted =
                mvc.perform(json(post(read + "/catalog"), sam, q("{'datasets':['ds_inventory']}")))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(restricted).doesNotContain(id);
        var session =
                JsonPath.<String>read(
                        body(json(post("/api/v1/sessions"), alice, q("{'title':'对象查询'}"))), "$.id");
        String parent = "/api/v1/sessions/" + session;
        mvc.perform(json(post(parent + "/messages"), alice, q("{'text':'什么是渠道日交易'}")))
                .andExpect(status().isAccepted());
        assertThat(body(as(get(parent + "/history"), alice)))
                .contains("dialogue", "渠道日交易")
                .doesNotContain("resultId");
        String data =
                q("""
                {'session':'%s','datasets':['ds_trade'],'measures':[{'asset':{'kind':'OBJECT','id':'%s','revision':1},'metric':'gmv'}],
                'groupKey':'province','filterKey':'channel','start':'2026-12-07','end':'2026-12-13'}
                """)
                        .formatted(session, id);
        var options = mapper.readTree(body(json(post(read + "/values"), alice, data)));
        assertThat(options.isArray()).isTrue();
        String key = options.get(0).path("id").asString();
        var withValue = mapper.readTree(data).deepCopy();
        ((tools.jackson.databind.node.ObjectNode) withValue).put("option", key);
        String selected = withValue.toString();
        mvc.perform(json(post(read + "/prepare"), ada, selected)).andExpect(status().isNotFound());
        var confirmation =
                mapper.readTree(
                        mvc.perform(json(post(read + "/prepare"), alice, selected))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        var execute =
                mapper.writeValueAsString(
                        Map.of(
                                "id",
                                confirmation.path("id").asString(),
                                "session",
                                session,
                                "datasets",
                                List.of("ds_trade")));
        mvc.perform(json(post(read + "/execute"), sam, execute)).andExpect(status().isNotFound());
        mvc.perform(json(post(read + "/execute"), alice, execute))
                .andExpect(status().isNoContent());
        mvc.perform(json(post(read + "/execute"), alice, execute)).andExpect(status().isNotFound());
        assertThat(body(as(get(parent + "/history"), alice)))
                .contains("resultId", "ontology", "objectRefs")
                .doesNotContain("fct_trade_di");
    }

    @Test
    void bundlePinsRevisionsAndRequiresAnotherApprover() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String first = create(sam, object("bundle_trade")).path("id").asString();
        String members =
                mapper.writeValueAsString(
                        Map.of(
                                "members",
                                List.of(Map.of("id", first, "expectedRev", 1)),
                                "refreshReferences",
                                false));
        var created =
                mapper.readTree(
                        mvc.perform(
                                        json(post(ROOT + "/bundles"), sam, members)
                                                .header("Idempotency-Key", "trade-bundle"))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        String id = created.path("id").asString();
        String base = ROOT + "/releases/" + id;
        var check =
                mapper.readTree(
                        mvc.perform(
                                        json(
                                                        post(base + "/validate"),
                                                        sam,
                                                        q("{'expectedRev':1,'mode':'COMPILE'}"))
                                                .header("Idempotency-Key", "trade-validation"))
                                .andExpect(status().isAccepted())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        String run = ROOT + "/validations/" + check.path("id").asString();
        long until = System.nanoTime() + java.time.Duration.ofSeconds(25).toNanos();
        while (System.nanoTime() < until
                && mapper.readTree(body(as(get(run), sam)))
                        .path("state")
                        .asString()
                        .equals("RUNNING")) {
            Thread.sleep(80);
        }
        mvc.perform(as(get(run), sam)).andExpect(jsonPath("$.state").value("REVIEWABLE"));
        mvc.perform(json(post(base + "/decide"), sam, q("{'expectedRev':3,'action':'SUBMIT'}")))
                .andExpect(status().isOk());
        mvc.perform(json(post(base + "/decide"), sam, q("{'expectedRev':4,'action':'APPROVE'}")))
                .andExpect(status().isForbidden());
        mvc.perform(json(post(base + "/decide"), ada, q("{'expectedRev':4,'action':'APPROVE'}")))
                .andExpect(status().isOk());
        mvc.perform(json(post(base + "/decide"), ada, q("{'expectedRev':5,'action':'PUBLISH'}")))
                .andExpect(status().isOk());
        mvc.perform(json(post(base + "/decide"), ada, q("{'expectedRev':5,'action':'PUBLISH'}")))
                .andExpect(status().isConflict());
        mvc.perform(as(get(base + "/outcomes"), sam))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.windows").isEmpty());
        mvc.perform(
                        json(
                                post(ROOT + "/assets/" + first + "/restore-draft"),
                                sam,
                                q("{'expectedRev':2,'sourceRev':1}")))
                .andExpect(jsonPath("$.state").value("DRAFT"));
        assertThat(semantics.forTenant("t1").ontologyAsset(first).orElseThrow().revision()).isOne();
    }

    @Test
    void staleApprovalRollbackAndResubmission() throws Exception {
        String sam = token("sam");
        String ada = token("ada");
        String id = approve(sam, ada, object("stale_trade"));
        semantics.update(b -> b);
        mvc.perform(json(post(action(id, "publish")), ada, q("{'expectedRev':4}")))
                .andExpect(status().isConflict());
        step(sam, id, "validate", 4);
        step(sam, id, "submit", 5);
        step(ada, id, "review", 6);
        var actor = DemoModel.admin("ada");
        tx.executeWithoutResult(status -> {
            service.transition(
                    actor,
                    id,
                    new OntologyGovernance.OntologyChange(7, null),
                    OntologyGovernance.State.PUBLISHED);
            status.setRollbackOnly();
        });
        assertThat(semantics.current(actor).ontologyAsset(id)).isEmpty();
        step(ada, id, "publish", 7);
        assertThat(
                        jdbc.sql(
                                        "SELECT COUNT(*) FROM ontology_transition WHERE tenant='t1'"
                                                + " AND id=? AND state='PUBLISHED'")
                                .param(id)
                                .query(Integer.class)
                                .single())
                .isOne();
    }

    @Test
    void onlyOneWriterWinsAndTenantMayReuseSameKey() throws Exception {
        var sam = DemoModel.steward("sam");
        var other = new Scope("other", "w1", "sam", sam.roles(), sam.attributes(), sam.clearance());
        var a = mapper.readValue(object("trade_cas"), OntologyAsset.class);
        var draft = service.save(sam, null, new OntologyEdit(null, a));
        assertThatThrownBy(() -> service.asset(other, draft.id(), 1L))
                .isInstanceOf(BiException.class);
        assertThatThrownBy(() -> service.save(other, draft.id(), new OntologyEdit(1L, a)))
                .isInstanceOf(BiException.class);
        assertThat(service.save(other, null, new OntologyEdit(null, a)).id())
                .isNotEqualTo(draft.id());
        assertThatThrownBy(() -> service.save(sam, null, new OntologyEdit(null, a)))
                .isInstanceOf(BiException.class);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> save =
                    () -> {
                        try {
                            service.save(sam, draft.id(), new OntologyEdit(1L, a));
                            return true;
                        } catch (BiException e) {
                            return false;
                        }
                    };
            List<Future<Boolean>> writes = pool.invokeAll(List.of(save, save));
            assertThat(writes.get(0).get()).isNotEqualTo(writes.get(1).get());
        }
    }
}
