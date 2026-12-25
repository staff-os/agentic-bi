package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.AccessExpiry;
import io.staffos.common.Scope;
import io.staffos.common.directory.UserDirectory;
import io.staffos.permission.PermissionDirectory;
import io.staffos.permission.PermissionStore;
import io.staffos.permission.TimedMembership;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PermissionApiTest extends ApiTestSupport {
    private static final String GMV_BY =
            "{'version':'semq/v1','metrics':['order_cnt'],'dimensions':['%s'],"
                    + "'time':{'range':{'relative':'last_week'}}}";
    private static final String OPEN =
            q("{'rowsEnabled':false,'unmatched':'NONE','rules':[],'columns':[]}");

    @Autowired private AccessExpiry expiry;
    @Autowired private PermissionStore store;
    @Autowired private PermissionDirectory permissions;
    @Autowired private Clock clock;
    @Autowired private UserDirectory users;

    /** 订阅、告警和周报运行时使用的权限：登记的身份加上此刻的授权。 */
    private Scope background(String user) {
        return permissions.resolve(users.find("t1", user).orElseThrow().scope());
    }

    private List<String> values(String user, String dim) throws Exception {
        String r = body(json(post("/api/v1/query"), token(user), q(GMV_BY.formatted(dim))));
        return JsonPath.read(r, "$.rows[*]." + dim);
    }

    @Test
    void onlyAdministratorsManagePermissions() throws Exception {
        String sam = token("sam");
        assertThat(
                        (Boolean)
                                JsonPath.read(
                                        body(as(get("/api/v1/permissions/capabilities"), sam)),
                                        "$.canManage"))
                .isFalse();
        assertThat(
                        (Boolean)
                                JsonPath.read(
                                        body(
                                                as(
                                                        get("/api/v1/permissions/capabilities"),
                                                        token("ada"))),
                                        "$.canManage"))
                .isTrue();
        mvc.perform(as(get("/api/v1/permissions/datasets"), sam)).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/v1/permissions/groups"), sam, q("{'name':'x'}")))
                .andExpect(status().isForbidden());
        mvc.perform(
                        json(
                                post("/api/v1/permissions/preview/query"),
                                sam,
                                q("{'user':'bob','dataset':'ds_trade','metric':'gmv'}")))
                .andExpect(status().isForbidden());
    }

    @Test
    void departmentApprovalAndInheritance() throws Exception {
        String root = "/api/v1/permissions/";
        String groups = root + "groups";
        String requests = root + "requests";
        String ada = token("ada");
        String alice = token("alice");
        String parent =
                JsonPath.read(
                        body(json(post(groups), ada, q("{'name':'南区总部','attrs':{'area':['华南']}}"))),
                        "$.id");
        String child =
                JsonPath.read(
                        body(
                                json(
                                        post(groups),
                                        ada,
                                        q("{'name':'运营部','parentId':'" + parent + "'}"))),
                        "$.id");
        try {
            mvc.perform(
                            json(
                                    put(groups + "/" + parent + "?version=1"),
                                    ada,
                                    q("{'name':'南区总部','parentId':'" + child + "'}")))
                    .andExpect(status().isBadRequest());
            mvc.perform(as(delete(groups + "/" + parent), ada)).andExpect(status().isBadRequest());
            mvc.perform(as(get(requests + "?review=true"), alice))
                    .andExpect(status().isForbidden());
            String apply = q("{'groupId':'" + child + "','reason':'查看华南订单'}");
            mvc.perform(json(post(requests), alice, apply)).andExpect(status().isNoContent());
            mvc.perform(json(post(requests), alice, apply)).andExpect(status().isConflict());
            assertThat(values("alice", "area")).containsExactly("华东");
            String id = JsonPath.read(body(as(get(requests), alice)), "$[0].id");
            String approve = requests + "/" + id + "?approve=true";
            mvc.perform(json(post(approve), alice, "{}")).andExpect(status().isForbidden());
            mvc.perform(json(post(approve), ada, "{}")).andExpect(status().isNoContent());
            mvc.perform(json(post(approve), ada, "{}")).andExpect(status().isConflict());
            assertThat(values("alice", "area")).containsExactlyInAnyOrder("华东", "华南");
            String bob = token("bob");
            mvc.perform(json(post(requests), bob, apply)).andExpect(status().isNoContent());
            String rejected = JsonPath.read(body(as(get(requests), bob)), "$[0].id");
            mvc.perform(json(post(requests + "/" + rejected + "?approve=false"), ada, "{}"))
                    .andExpect(status().isNoContent());
            assertThat(body(as(get(requests), bob))).contains("REJECTED").doesNotContain("alice");
            mvc.perform(json(post(requests), ada, apply)).andExpect(status().isNoContent());
            String own = JsonPath.read(body(as(get(requests), ada)), "$[0].id");
            mvc.perform(json(post(requests + "/" + own + "?approve=true"), ada, "{}"))
                    .andExpect(status().isForbidden());
        } finally {
            mvc.perform(as(delete(groups + "/" + child), ada)).andExpect(status().isOk());
            mvc.perform(as(delete(groups + "/" + parent), ada)).andExpect(status().isOk());
        }
        assertThat(values("alice", "area")).containsExactly("华东");
    }

    @Test
    void temporaryAccessExpiresEverywhereAtOnce() throws Exception {
        String groups = "/api/v1/permissions/groups";
        String requests = "/api/v1/permissions/requests";
        String ada = token("ada");
        String alice = token("alice");
        String id =
                JsonPath.read(
                        body(json(post(groups), ada, q("{'name':'华南临时','attrs':{'area':['华南']}}"))),
                        "$.id");
        try {
            mvc.perform(
                            json(
                                    post(requests),
                                    alice,
                                    q("{'groupId':'" + id + "','reason':'x','days':366}")))
                    .andExpect(status().isBadRequest());
            apply(alice, ada, id, 2);
            assertThat(values("alice", "area")).containsExactlyInAnyOrder("华东", "华南");
            assertThat(notices(alice)).isEmpty();
            assertThat(expiry.tick()).isEqualTo(1);
            assertThat(expiry.tick()).isZero();
            assertThat(notices(alice)).singleElement().asString().contains("华南临时");

            // 续期：选项中仍可选择，通过后顺延并重新计算提醒
            List<String> ends =
                    JsonPath.read(
                            body(as(get(requests + "/options"), alice)),
                            "$[?(@.id=='" + id + "')].endsAt");
            assertThat(ends).hasSize(1).doesNotContainNull();
            apply(alice, ada, id, 1);
            assertThat((Boolean) JsonPath.read(body(as(get(requests), alice)), "$[0].renewal"))
                    .isTrue();
            assertThat(expiry.tick()).isEqualTo(1);

            String result =
                    JsonPath.read(
                            body(json(post("/api/v1/query"), alice, q(GMV_BY.formatted("area")))),
                            "$.resultId");
            String csv = "/api/v1/results/" + result + "/csv";
            assertThat(body(as(get(csv), alice))).contains("华南");
            assertThat(background("alice").attribute("area")).contains("华南");
            // 到期：只改到期时间，之后每个入口的下一次请求都按新范围计算
            Instant now = clock.instant();
            store.saveMembership(
                    new TimedMembership(
                            "t1", id, "alice", now.minusSeconds(60), now.minusMillis(1), "ada"));
            permissions.invalidate("t1");
            assertThat(values("alice", "area")).containsExactly("华东");
            mvc.perform(as(get(csv), alice)).andExpect(status().isForbidden());
            mvc.perform(as(get("/api/v1/results/" + result), alice))
                    .andExpect(status().isForbidden());
            assertThat(background("alice").attribute("area")).containsExactly("华东");

            apply(alice, ada, id, 5);
            String revoke = groups + "/" + id + "/temporary/alice";
            mvc.perform(as(delete(revoke), alice)).andExpect(status().isForbidden());
            mvc.perform(as(delete(revoke), ada)).andExpect(status().isNoContent());
            assertThat(values("alice", "area")).containsExactly("华东");
        } finally {
            mvc.perform(as(delete(groups + "/" + id), ada)).andExpect(status().isOk());
        }
    }

    private void apply(String user, String admin, String group, int days) throws Exception {
        String requests = "/api/v1/permissions/requests";
        mvc.perform(
                        json(
                                post(requests),
                                user,
                                q(
                                        "{'groupId':'"
                                                + group
                                                + "','reason':'临时支援','days':"
                                                + days
                                                + "}")))
                .andExpect(status().isNoContent());
        String id = JsonPath.read(body(as(get(requests), user)), "$[0].id");
        mvc.perform(json(post(requests + "/" + id + "?approve=true"), admin, "{}"))
                .andExpect(status().isNoContent());
    }

    private List<String> notices(String user) throws Exception {
        return JsonPath.read(
                body(as(get("/api/v1/inbox"), user)), "$[?(@.title =~ /.*临时权限即将到期/)].title");
    }

    @Test
    void aGroupWidensWhatItsMembersSee() throws Exception {
        String ada = token("ada");
        assertThat(values("alice", "area")).containsExactly("华东");
        String created =
                body(
                        json(
                                post("/api/v1/permissions/groups"),
                                ada,
                                q("{'name':'华南支援','members':['alice'],'attrs':{'area':['华南']}}")));
        String id = JsonPath.read(created, "$.id");
        try {
            assertThat(values("alice", "area")).containsExactlyInAnyOrder("华东", "华南");
            String users = body(as(get("/api/v1/permissions/users"), ada));
            List<List<String>> groups = JsonPath.read(users, "$[?(@.userId=='alice')].groups");
            assertThat(groups).singleElement().asList().containsExactly(id);
            mvc.perform(
                            json(
                                    put("/api/v1/permissions/groups/" + id + "?version=9"),
                                    ada,
                                    q("{'name':'华南支援'}")))
                    .andExpect(status().isConflict());
        } finally {
            mvc.perform(as(delete("/api/v1/permissions/groups/" + id), ada))
                    .andExpect(status().isOk());
        }
        assertThat(values("alice", "area")).containsExactly("华东");
    }

    @Test
    void datasetRulesApplyAndThePreviewShowsThem() throws Exception {
        String ada = token("ada");
        String settings = body(as(get("/api/v1/permissions/datasets/ds_trade"), ada));
        int version = JsonPath.read(settings, "$.version");
        String policy =
                q(
                        "{'rowsEnabled':true,'unmatched':'ALL','exempt':{'everyone':false,'users':[],'groups':[]},"
                            + "'rules':[{'name':'只看直播','targets':{'everyone':false,'users':['bob'],'groups':[]},"
                            + "'conditions':[{'field':'channel','values':['直播']}]}],"
                            + "'columns':[{'field':'top_buyer_phone','mask':'KEEP_ENDS'}]}");
        String saved =
                body(
                        json(
                                put("/api/v1/permissions/datasets/ds_trade?version=" + version),
                                ada,
                                policy));
        int next = JsonPath.read(saved, "$.version");
        try {
            assertThat((String) JsonPath.read(saved, "$.policy.rules[0].id")).isEqualTo("r1");
            assertThat(values("bob", "channel")).containsExactly("直播");
            assertThat(values("alice", "channel")).hasSize(4);
            mvc.perform(
                            json(
                                    put("/api/v1/permissions/datasets/ds_trade?version=" + version),
                                    ada,
                                    policy))
                    .andExpect(status().isConflict());

            String explained =
                    body(as(get("/api/v1/permissions/explain?user=bob&dataset=ds_trade"), ada));
            List<String> texts = JsonPath.read(explained, "$.rows[*].text");
            assertThat(texts).contains("命中规则「只看直播」（点名适用）：渠道 属于 直播");
            String preview =
                    body(
                            json(
                                    post("/api/v1/permissions/preview/query"),
                                    ada,
                                    q(
                                            "{'user':'bob','dataset':'ds_trade','metric':'order_cnt','dimension':'channel'}")));
            assertThat(JsonPath.<List<String>>read(preview, "$.rows[*].channel"))
                    .containsExactly("直播");
            String rows =
                    body(
                            json(
                                    post("/api/v1/permissions/preview/rows"),
                                    ada,
                                    q("{'user':'alice','dataset':'ds_trade'}")));
            List<String> masked = JsonPath.read(rows, "$.masked");
            assertThat(masked).containsExactly("top_buyer_phone");
            String list = body(as(get("/api/v1/permissions/datasets"), ada));
            List<Boolean> enabled = JsonPath.read(list, "$[?(@.key=='ds_trade')].rowsEnabled");
            assertThat(enabled).containsExactly(true);
        } finally {
            mvc.perform(
                            json(
                                    put("/api/v1/permissions/datasets/ds_trade?version=" + next),
                                    ada,
                                    OPEN))
                    .andExpect(status().isOk());
        }
        assertThat(values("bob", "channel")).hasSize(4);
    }

    @Test
    void personalGrantsAreSetAndCleared() throws Exception {
        String ada = token("ada");
        String u =
                body(
                        json(
                                put("/api/v1/permissions/users/bob/grant"),
                                ada,
                                q("{'attrs':{'area':['华北']},'clearance':2}")));
        try {
            assertThat(JsonPath.<List<String>>read(u, "$.attrs.area")).containsExactly("华南", "华北");
            assertThat(values("bob", "area")).containsExactlyInAnyOrder("华南", "华北");
        } finally {
            mvc.perform(json(put("/api/v1/permissions/users/bob/grant"), ada, q("{'attrs':{}}")))
                    .andExpect(status().isOk());
        }
        assertThat(values("bob", "area")).containsExactly("华南");
    }
}
