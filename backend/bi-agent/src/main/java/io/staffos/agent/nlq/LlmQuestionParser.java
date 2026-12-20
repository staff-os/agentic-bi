package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Model-based parser: the model writes sq/1 from a catalog of the metrics and dimensions the user
 * can see, never SQL. The output is parsed and compiled before it is accepted; on an error the
 * model gets one repair attempt with the error message. Anything still wrong falls back to the
 * rule-based parser, so the model can only make answers more complete, never unchecked.
 */
public final class LlmQuestionParser implements QuestionParser {
  private final LlmClient llm;
  private final QueryService queries;
  private final RuleBasedQuestionParser rules;

  public LlmQuestionParser(LlmClient llm, QueryService queries, RuleBasedQuestionParser rules) {
    this.llm = llm;
    this.queries = queries;
    this.rules = rules;
  }

  @Override
  public ParseOutcome parse(String question, SemanticModel model, Scope scope) {
    ParseOutcome ruled = rules.parse(question, model, scope);
    if (ruled instanceof ParseOutcome.Understood u && u.source().startsWith("verified:")) {
      return ruled;
    }
    if (ruled instanceof ParseOutcome.Clarify c && "value".equals(c.kind())) {
      return ruled;
    }
    String system = system(model, scope);
    String answer = llm.complete(system, question);
    for (int attempt = 0; attempt < 2; attempt++) {
      try {
        SemanticQuery q = queries.parser().parse(extractJson(answer));
        queries.compile(q, model, scope);
        QuestionFrame frame = QuestionFrame.fromQuery(q, List.of());
        // 模型不得把已解析的显式拆分静默降级成合计。
        if (ruled instanceof ParseOutcome.Understood expected
            && !frame.dimensions().containsAll(expected.frame().dimensions())) {
          return ruled;
        }
        List<String> understood = new java.util.ArrayList<>(FrameText.understood(frame, model));
        understood.add(0, "由模型解析为语义查询");
        frame = frame.withUnderstood(understood);
        return new ParseOutcome.Understood(q, frame, "model");
      } catch (BiException e) {
        if (attempt == 0) {
          answer =
              llm.complete(
                  system, question + "\n\n上一次输出有误：" + e.getMessage() + "\n只输出修正后的 sq/1 JSON。");
        }
      }
    }
    return ruled;
  }

  /**
   * Follow-ups and clarification choices are settled by the rules, so the model never changes
   * conditions the user did not mention; new questions go to the model as before.
   */
  @Override
  public ParseOutcome parse(String question, SemanticModel model, Scope scope, Turn turn) {
    if (turn.previous() == null && turn.choice() == null) {
      return parse(question, model, scope);
    }
    ParseOutcome ruled = rules.parse(question, model, scope, turn);
    if (turn.choice() != null
        || ruled instanceof ParseOutcome.Clarify
        || ruled instanceof ParseOutcome.Understood u && u.followUp() != null) {
      return ruled;
    }
    return parse(question, model, scope);
  }

  static String extractJson(String text) {
    int start = text.indexOf('{');
    int end = text.lastIndexOf('}');
    return start >= 0 && end > start ? text.substring(start, end + 1) : text;
  }

  private static String system(SemanticModel model, Scope scope) {
    String metrics =
        model.metrics().stream()
            .filter(m -> SemanticSearch.queryable(model, m, scope))
            .map(LlmQuestionParser::describe)
            .collect(Collectors.joining("\n"));
    String dims =
        model.dimensions().stream()
            .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
            .map(LlmQuestionParser::describe)
            .collect(Collectors.joining("\n"));
    return """
    你把业务问题翻译成 sq/1 语义查询 JSON。只输出 JSON，不要解释，不要写 SQL。
    结构：{"version":"sq/1","metrics":[...],"dimensions":[...],"filters":{"field":..,"op":..,"value":..},
    "time":{"grain":"day|week|month","range":{"relative":"last_week|this_month|last_n_days|...","n":7},
    "compare":"wow|mom|yoy|dod"},"order_by":[{"field":..,"desc":true}],"limit":10}
    只能使用下列指标与维度的 key。

    指标：
    {{metrics}}

    维度：
    {{dimensions}}
    """
        .replace("{{metrics}}", metrics)
        .replace("{{dimensions}}", dims);
  }

  private static String describe(Metric m) {
    return "- " + m.key() + "：" + m.name() + "（" + String.join("、", m.synonyms()) + "）";
  }

  private static String describe(Dimension d) {
    String values =
        d.values().stream()
            .map(Dimension.DimensionValue::value)
            .limit(12)
            .collect(Collectors.joining("、"));
    return "- " + d.key() + "：" + d.name() + (values.isEmpty() ? "" : "，取值：" + values);
  }
}
