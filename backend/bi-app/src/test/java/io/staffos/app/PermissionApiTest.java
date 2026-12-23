package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.Test;

class PermissionApiTest extends ApiTestSupport {
  private static final String GMV_BY =
      "{'version':'semq/v1','metrics':['order_cnt'],'dimensions':['%s'],"
          + "'time':{'range':{'relative':'last_week'}}}";
  private static final String OPEN =
      q("{'rowsEnabled':false,'unmatched':'NONE','rules':[],'columns':[]}");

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
                    body(as(get("/api/v1/permissions/capabilities"), sam)), "$.canManage"))
        .isFalse();
    assertThat(
            (Boolean)
                JsonPath.read(
                    body(as(get("/api/v1/permissions/capabilities"), token("ada"))), "$.canManage"))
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
            body(json(post(groups), ada, q("{'name':'南区总部','attrs':{'area':['华南']}}"))), "$.id");
    String child =
        JsonPath.read(
            body(json(post(groups), ada, q("{'name':'运营部','parentId':'" + parent + "'}"))), "$.id");
    try {
      mvc.perform(
              json(
                  put(groups + "/" + parent + "?version=1"),
                  ada,
                  q("{'name':'南区总部','parentId':'" + child + "'}")))
          .andExpect(status().isBadRequest());
      mvc.perform(as(delete(groups + "/" + parent), ada)).andExpect(status().isBadRequest());
      mvc.perform(as(get(requests + "?review=true"), alice)).andExpect(status().isForbidden());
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
      mvc.perform(as(delete("/api/v1/permissions/groups/" + id), ada)).andExpect(status().isOk());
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
        body(json(put("/api/v1/permissions/datasets/ds_trade?version=" + version), ada, policy));
    int next = JsonPath.read(saved, "$.version");
    try {
      assertThat((String) JsonPath.read(saved, "$.policy.rules[0].id")).isEqualTo("r1");
      assertThat(values("bob", "channel")).containsExactly("直播");
      assertThat(values("alice", "channel")).hasSize(4);
      mvc.perform(
              json(put("/api/v1/permissions/datasets/ds_trade?version=" + version), ada, policy))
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
      assertThat(JsonPath.<List<String>>read(preview, "$.rows[*].channel")).containsExactly("直播");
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
      mvc.perform(json(put("/api/v1/permissions/datasets/ds_trade?version=" + next), ada, OPEN))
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
