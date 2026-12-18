package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.staffos.app.store.OutboxDeliveryChannel;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Evolution cards and report schedules through HTTP. */
class GovernanceApiTest extends ApiTestSupport {
  @Autowired OutboxDeliveryChannel outbox;

  @Test
  void aliasCardsFromConversationGoToTheStewardQueue() throws Exception {
    String alice = token("alice");
    String sid = JsonPath.read(body(json(post("/api/v1/sessions"), alice, "{}")), "$.id");
    mvc.perform(
            json(post("/api/v1/sessions/" + sid + "/messages"), alice, q("{'text':'华东一区就是华东'}")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.settlementCards").value(1));

    mvc.perform(as(get("/api/v1/evolution/cards"), alice)).andExpect(status().isForbidden());
    String sam = token("sam");
    List<String> ids =
        JsonPath.read(
            body(as(get("/api/v1/evolution/cards"), sam)), "$[?(@.status == 'PENDING')].id");
    assertThat(ids).isNotEmpty();
    mvc.perform(as(post("/api/v1/evolution/cards/" + ids.get(0) + "/confirm"), sam))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ACTIVE"));
  }

  @Test
  void schedulesRunWithTheOwnersPermissionsAndDeliverThroughTheOutbox() throws Exception {
    String alice = token("alice");
    String body =
        body(
            json(
                post("/api/v1/schedules"),
                alice,
                q(
                    "{'name':'华东周报','skill':'weekly-business-report','cron':'0 0 9 * * MON',"
                        + "'variables':{},'recipients':['east@example.com']}")));
    String id = JsonPath.read(body, "$.id");
    mvc.perform(as(post("/api/v1/schedules/" + id + "/run"), token("bob")))
        .andExpect(status().isForbidden());
    String delivery = body(as(post("/api/v1/schedules/" + id + "/run"), alice));
    String status = JsonPath.read(delivery, "$.status");
    assertThat(status).isIn("DELIVERED", "WITHHELD");
    if ("DELIVERED".equals(status)) {
      assertThat(outbox.queued(id)).isEqualTo(1);
    }
    mvc.perform(as(delete("/api/v1/schedules/" + id), alice)).andExpect(status().isOk());
    mvc.perform(
            json(
                post("/api/v1/schedules"),
                alice,
                q("{'name':'x','skill':'weekly-business-report','cron':'nope'}")))
        .andExpect(status().isBadRequest());
  }
}
