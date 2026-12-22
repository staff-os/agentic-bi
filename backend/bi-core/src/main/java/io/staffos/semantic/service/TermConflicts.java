package io.staffos.semantic.service;

import io.staffos.common.Scope;
import io.staffos.semantic.model.BusinessTerm;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whether a new word for something in the catalog collides with names already in use. Questions are
 * read by the longest name found in them, so a clash silently changes what other questions mean.
 */
public final class TermConflicts {
  /** Words that mean a period, a comparison or a count in any question. */
  private static final Pattern RESERVED =
      Pattern.compile(
          "([今昨前明]天?|[上本这下去今前][个]?(天|日|周|星期|月|季度?|年)|最近|近期|同比|环比|对比|相比|趋势"
              + "|占比|比例|排名|排行|总共|合计|多少|几个|哪些|哪个|什么|各个?|每个?|所有|全部|其他|其它)+");

  private TermConflicts() {}

  /**
   * What was found.
   *
   * @param blockers the words cannot be used
   * @param warnings the words can be used if somebody accepts the consequences
   */
  public record Findings(List<String> blockers, List<String> warnings) {
    public Findings {
      blockers = List.copyOf(blockers);
      warnings = List.copyOf(warnings);
    }
  }

  /** A name in the catalog and what it stands for. */
  private record Name(String text, String owner, boolean same, boolean visible) {}

  /**
   * Checks a new word against the names the tenant's users already use.
   *
   * @param words the catalog in the tenant's words
   */
  public static Findings of(SemanticModel words, BusinessTerm added, Scope scope) {
    String alias = added.text();
    String term = normal(alias);
    if (term.codePointCount(0, term.length()) < 2) {
      return new Findings(List.of("「" + alias + "」太短，会误伤其他问题"), List.of());
    }
    if (RESERVED.matcher(term).matches()) {
      return new Findings(List.of("「" + alias + "」是时间、比较或计数用词，不能作为别名"), List.of());
    }
    String meaning = meaning(words, added);
    Set<String> blockers = new LinkedHashSet<>();
    Set<String> warnings = new LinkedHashSet<>();
    for (Name n : names(words, added, scope)) {
      String text = normal(n.text());
      if (text.isEmpty()) {
        continue;
      }
      // 不可见业务域里的名称只说明有冲突，不透露是什么。
      String owner = n.visible() ? n.owner() : "你无权查看的一个名称";
      if (text.equals(term)) {
        blockers.add(
            n.same() ? "「" + alias + "」已经是" + owner + "的名称" : "「" + alias + "」已经用于" + owner);
      } else if (!n.same() && text.contains(term)) {
        warnings.add("「" + alias + "」是" + owner + "的一部分，单独出现时会被理解为「" + meaning + "」");
      } else if (!n.same() && text.length() >= 2 && term.contains(text)) {
        warnings.add("「" + alias + "」包含" + owner + "，出现时不再按原名称理解");
      }
    }
    return new Findings(
        List.copyOf(blockers), blockers.isEmpty() ? List.copyOf(warnings) : List.of());
  }

  /** Whether another tenant uses the word for something else, which rules out sharing it. */
  public static boolean takenElsewhere(SemanticModel model, BusinessTerm shared) {
    String term = normal(shared.text());
    return model.terms().stream()
        .filter(t -> !t.id().equals(shared.id()) && normal(t.text()).equals(term))
        .anyMatch(t ->
            t.kind() != shared.kind()
                || !t.target().equals(shared.target())
                || !Objects.equals(t.value(), shared.value()));
  }

  /** What the word will stand for, as the catalog calls it. */
  private static String meaning(SemanticModel model, BusinessTerm t) {
    String value = t.value();
    if (value != null) {
      return value;
    }
    return t.kind() == BusinessTerm.Kind.METRIC
        ? model.metric(t.target()).map(m -> m.name()).orElse(t.target())
        : model.dimension(t.target()).map(Dimension::name).orElse(t.target());
  }

  private static List<Name> names(SemanticModel model, BusinessTerm added, Scope scope) {
    List<Name> out = new ArrayList<>();
    for (var m : model.metrics()) {
      boolean seen = SemanticSearch.visible(model, m.domain(), scope);
      boolean same = names(added, BusinessTerm.Kind.METRIC, m.key());
      String owner = "指标「" + m.name() + "」";
      out.add(new Name(m.name(), owner, same, seen));
      m.synonyms().forEach(s -> out.add(new Name(s, owner, same, seen)));
    }
    for (var ds : model.datasets()) {
      boolean seen = SemanticSearch.visible(model, ds.domain(), scope);
      out.add(new Name(ds.name(), "数据集「" + ds.name() + "」", false, seen));
    }
    for (Dimension d : model.dimensions()) {
      boolean seen = SemanticSearch.visible(model, d.domain(), scope);
      boolean itself = names(added, BusinessTerm.Kind.DIMENSION, d.key());
      String owner = "维度「" + d.name() + "」";
      out.add(new Name(d.name(), owner, itself, seen));
      d.synonyms().forEach(s -> out.add(new Name(s, owner, itself, seen)));
      for (var v : d.values()) {
        boolean same =
            names(added, BusinessTerm.Kind.VALUE, d.key()) && v.value().equals(added.value());
        String of = d.name() + "「" + v.value() + "」";
        out.add(new Name(v.value(), of, same, seen));
        v.aliases().forEach(a -> out.add(new Name(a, of, same, seen)));
      }
    }
    return out;
  }

  private static boolean names(BusinessTerm t, BusinessTerm.Kind kind, String key) {
    return t.kind() == kind && t.target().equals(key);
  }

  private static String normal(String s) {
    return s.strip().toLowerCase(Locale.ROOT);
  }
}
