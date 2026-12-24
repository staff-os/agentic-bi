package io.staffos.query.compile;

import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * SQL that counts rows of a dataset's base table for quality checks. Only counts leave the
 * database, never a value. Expressions come from the semantic model.
 */
public final class ProfileSql {
  private ProfileSql() {}

  /** A statement with its bind parameters. */
  public record Statement(String sql, List<Object> params) {
    public Statement {
      params = List.copyOf(params);
    }
  }

  /**
   * One row of counts: the rows of {@code day} and of each of the {@code before} days ahead of it,
   * latest first, then the rows of {@code day} where each field is missing. Without a day the whole
   * table is counted.
   *
   * @param time time field on the base table; null counts the whole table
   */
  public static Statement counts(
      Dataset ds,
      @Nullable DatasetField time,
      @Nullable LocalDate day,
      int before,
      List<DatasetField> fields,
      Dialect dialect) {
    List<Sql> columns = new ArrayList<>();
    if (time == null || day == null) {
      columns.add(new Sql().add("COUNT(*)"));
      fields.forEach(f -> columns.add(count(new Sql().add(missing(f)))));
    } else {
      for (int i = 0; i <= before; i++) {
        columns.add(count(on(time, day.minusDays(i), day.minusDays(i), dialect)));
      }
      for (DatasetField f : fields) {
        columns.add(count(on(time, day, day, dialect).add(" AND " + missing(f))));
      }
    }
    Sql sql = new Sql().add("SELECT ");
    for (int i = 0; i < columns.size(); i++) {
      sql.add(i == 0 ? "" : ", ").add(columns.get(i)).add(" AS c" + i);
    }
    sql.add(from(ds));
    if (time != null && day != null) {
      sql.add(" WHERE ").add(on(time, day.minusDays(before), day, dialect));
    }
    return new Statement(sql.text(), sql.params());
  }

  /** How many key values repeat, and the rows they cover, on a day or in the whole table. */
  public static Statement duplicates(
      Dataset ds,
      @Nullable DatasetField time,
      @Nullable LocalDate day,
      List<DatasetField> keys,
      Dialect dialect) {
    Sql sql =
        new Sql()
            .add("SELECT COUNT(*) AS k, SUM(q.n) AS n FROM (SELECT COUNT(*) AS n")
            .add(from(ds));
    if (time != null && day != null) {
      sql.add(" WHERE ").add(on(time, day, day, dialect));
    }
    sql.add(" GROUP BY ")
        .add(String.join(", ", keys.stream().map(DatasetField::expr).toList()))
        .add(" HAVING COUNT(*) > 1) q");
    return new Statement(sql.text(), sql.params());
  }

  private static String from(Dataset ds) {
    return " FROM " + ds.fromSource() + " " + ds.baseAlias();
  }

  private static String missing(DatasetField f) {
    return "(" + f.expr() + ") IS NULL";
  }

  private static Sql count(Sql condition) {
    return new Sql().add("SUM(CASE WHEN ").add(condition).add(" THEN 1 ELSE 0 END)");
  }

  private static Sql on(DatasetField time, LocalDate from, LocalDate to, Dialect dialect) {
    return TimeColumn.inPeriod(time, time.expr(), new Period(from, to), dialect);
  }
}
