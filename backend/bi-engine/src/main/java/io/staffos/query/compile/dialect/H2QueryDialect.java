package io.staffos.query.compile.dialect;

/** H2 查询编译方言。 */
public final class H2QueryDialect extends QueryDialect {
  public H2QueryDialect() {
    super("DOUBLE PRECISION");
  }

  @Override
  protected String period(String expr, String grain) {
    return super.period(expr, "week".equals(grain) ? "iso_week" : grain);
  }
}
