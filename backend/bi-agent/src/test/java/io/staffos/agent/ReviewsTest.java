package io.staffos.agent;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.Reviews.Entry;
import io.staffos.agent.Reviews.Mode;
import io.staffos.agent.tool.ToolCall;
import io.staffos.agent.tool.ToolOutput;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.protocol.FilterNode;
import io.staffos.review.AnalysisReport;
import io.staffos.review.Claim;
import io.staffos.review.Evidence;
import io.staffos.review.ReviewAgent;
import io.staffos.review.ReviewResult;
import io.staffos.review.ReviewResult.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 三个入口共用的审查：模式、统计，以及传给审查的内容不外泄。 */
class ReviewsTest {
    /** 数字都有证据，但没有说明贡献度怎样算出。 */
    private static final AnalysisReport UNDECLARED =
            new AnalysisReport(
                    "t",
                    "c",
                    List.of(new Claim("直播变化最大", Claim.Kind.FACT, List.of(), List.of())),
                    List.of(
                            new Evidence(
                                    "drill",
                                    "按渠道拆解",
                                    List.of("channel", "contribution"),
                                    List.of(Map.of("channel", "直播", "contribution", 1d)),
                                    false,
                                    "fp")));

    private final List<String> seen = new ArrayList<>();

    private Verdict verdict(Mode mode, Entry entry) {
        Reviews reviews = new Reviews(new ReviewAgent());
        reviews.use(
                mode,
                (from, used, found) -> seen.add(from + " " + used + " " + found.findings().size()));
        ReviewResult r = reviews.review(entry, UNDECLARED, Map.of(), null, null);
        assertThat(r).isNotNull();
        return r.verdict();
    }

    @Test
    void shadowModeOnlyCounts() {
        assertThat(verdict(Mode.OFF, Entry.CHAT)).isEqualTo(Verdict.PASS);
        assertThat(seen).isEmpty();
        assertThat(verdict(Mode.SHADOW, Entry.REPORT)).isEqualTo(Verdict.PASS);
        assertThat(verdict(Mode.ACTIVE, Entry.CHAT)).isEqualTo(Verdict.INSUFFICIENT_EVIDENCE);
        assertThat(seen).containsExactly("REPORT SHADOW 1", "CHAT ACTIVE 1");
    }

    @Test
    void alertsAreAlwaysChecked() {
        assertThat(verdict(Mode.OFF, Entry.ALERT)).isEqualTo(Verdict.INSUFFICIENT_EVIDENCE);
        assertThat(verdict(Mode.SHADOW, Entry.ALERT)).isEqualTo(Verdict.INSUFFICIENT_EVIDENCE);
        assertThat(seen).containsExactly("ALERT ACTIVE 1", "ALERT ACTIVE 1");
    }

    @Test
    void nothingToReviewIsNotCounted() {
        Reviews reviews = new Reviews(new ReviewAgent());
        reviews.use(Mode.ACTIVE, (from, used, found) -> seen.add("x"));
        assertThat(reviews.review(Entry.CHAT, null, Map.<String, ToolOutput>of(), null, null))
                .isNull();
        assertThat(seen).isEmpty();
    }

    /** 「或」连接和排除的条件不能说明变化在哪里。 */
    @Test
    void onlyValuesThatMustHoldAreFixed() {
        var east = FilterNode.leaf("area", "eq", "华东");
        var live = FilterNode.leaf("channel", "in", List.of("直播", "搜索"));
        assertThat(ToolCall.fixed(FilterNode.and(List.of(east, live))))
                .containsEntry("area", List.of("华东"))
                .containsEntry("channel", List.of("直播", "搜索"));
        assertThat(ToolCall.fixed(FilterNode.or(List.of(east, live)))).isEmpty();
        assertThat(ToolCall.fixed(FilterNode.leaf("area", "ne", "华东"))).isEmpty();
        assertThat(ToolCall.fixed(null)).isEmpty();
    }

    /** 三个入口的正常结果都通过，结构说明和核对用的明细不进入会话事件。 */
    @Test
    void soundReportsPassEverywhereAndInternalsStayInternal() {
        AgentFixture f = new AgentFixture();
        f.agent.reviewing(
                Mode.ACTIVE, (from, used, found) -> seen.add(from + " " + found.findings()));
        var who = DemoModel.steward("alice");
        String sid = f.agent.createSession(who, "归因").id();
        f.agent.ask(sid, "为什么上周GMV下滑了", who);
        f.agent.runSkill("weekly-business-report", Map.of(), who);
        f.agent.attribute("gmv", "last_week", "wow", Map.of(), who);
        assertThat(seen).containsExactly("CHAT []", "REPORT []", "ALERT []");
        assertThat(f.events.after(sid, 0).toString())
                .contains("drill:channel")
                .doesNotContain("Breakdown[", "Path[", "path:gmv/2", "Cause[");
    }
}
