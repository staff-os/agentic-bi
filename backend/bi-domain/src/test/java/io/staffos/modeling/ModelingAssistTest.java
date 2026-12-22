package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.staffos.common.BiException;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.ValueSpec;
import io.staffos.modeling.DescriptionDrafts.Checked;
import io.staffos.modeling.JoinFinder.JoinOption;
import io.staffos.modeling.ModelingService.CreateRequest;
import io.staffos.modeling.ReviewState.Finding;
import io.staffos.modeling.ReviewState.Kind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Hints while modeling: joins by value, look-alike tables, changed data, drafted texts. */
class ModelingAssistTest {
  private static final String TENANT = ModelingFixture.TENANT;
  private final ModelingFixture fx = new ModelingFixture();
  private final JdbcTemplate db = new JdbcTemplate(fx.h2);

  @AfterEach
  void close() {
    fx.close();
  }

  private void run(String... statements) {
    for (String s : statements) {
      db.execute(s);
    }
    fx.dataSources.sync("*", "warehouse");
  }

  private DatasetSpec create(String key, String table) {
    return fx.service
        .create(
            TENANT, "sam", new CreateRequest(key, "数据集" + key, null, "trade", "warehouse", table))
        .draft();
  }

  // ------------------------------------------------------------------ joins by value

  /** Visits with a province number, a shop code, a rank and a phone, and tables to join. */
  private void shops() {
    run(
        "CREATE TABLE fct_visit_di (dt DATE, shop VARCHAR(8), province_id INT, floor_no INT,"
            + " contact_phone VARCHAR(16), visits INT)",
        "CREATE TABLE dim_store (store_code VARCHAR(8), store_name VARCHAR(16), city VARCHAR(8),"
            + " owner_phone VARCHAR(16))",
        "CREATE TABLE dim_province (id INT PRIMARY KEY, title VARCHAR(8))",
        "CREATE TABLE dim_weekday (day_no INT PRIMARY KEY, label VARCHAR(8))",
        "CREATE TABLE dim_store_event (store_code VARCHAR(8), event_name VARCHAR(16))",
        "CREATE TABLE dim_store_part (part_code VARCHAR(8))");
    for (int i = 1; i <= 20; i++) {
      String shop = "S%03d".formatted(i);
      String phone = "1390000%04d".formatted(i);
      db.update(
          "INSERT INTO fct_visit_di VALUES (DATE '2026-12-01', ?, ?, ?, ?, 10)",
          shop,
          i % 5 + 1,
          i % 6 + 1,
          phone);
      // 有一家门店没有登记，匹配率 95%。
      if (i < 20) {
        db.update("INSERT INTO dim_store VALUES (?, ?, ?, ?)", shop, "门店" + i, "城市" + i % 3, phone);
      }
      db.update("INSERT INTO dim_store_event VALUES (?, '开业')", shop);
      db.update("INSERT INTO dim_store_event VALUES (?, '促销')", shop);
      if (i <= 17) {
        db.update("INSERT INTO dim_store_part VALUES (?)", shop);
      }
    }
    for (int i = 1; i <= 7; i++) {
      db.update("INSERT INTO dim_province VALUES (?, ?)", i, "省" + i);
      db.update("INSERT INTO dim_weekday VALUES (?, ?)", i, "周" + i);
    }
  }

  @Test
  void joinsAreRecommendedByValueAndCoincidencesAreLeftOut() {
    shops();
    DatasetSpec d = create("visits", "fct_visit_di");
    JoinFinder.Found found =
        new JoinFinder(fx.service, fx.dataSources)
            .find(TENANT, "visits", d, null, ModelingFixture.SAM);

    // 逐条复核：重复键（活动表）、匹配不足（85%）、连续编号（星期、楼层）和手机号都不推荐。
    assertThat(found.options())
        .extracting(JoinOption::baseColumn, JoinOption::table, JoinOption::lookupColumn)
        .containsExactly(
            tuple("province_id", "dim_province", "id"), tuple("shop", "dim_store", "store_code"));
    JoinOption store = found.options().get(1);
    assertThat(store.matchRate()).isEqualTo(0.95);
    assertThat(store.sampled()).isEqualTo(20);
    assertThat(store.examples()).hasSize(3).allMatch(v -> v.startsWith("S0"));
    assertThat(found.unchecked()).isZero();
    assertThat(fx.store.find("visits").orElseThrow().draft().joins()).isEmpty();
  }

  @Test
  void oneTableCanBeAskedForAndMustBeAvailable() {
    shops();
    DatasetSpec d = create("visits", "fct_visit_di");
    JoinFinder finder = new JoinFinder(fx.service, fx.dataSources);
    assertThat(finder.find(TENANT, "visits", d, "dim_store", ModelingFixture.SAM).options())
        .extracting(JoinOption::table)
        .containsExactly("dim_store");
    assertThatThrownBy(() -> finder.find(TENANT, "visits", d, "fct_visit_di", ModelingFixture.SAM))
        .isInstanceOf(BiException.class)
        .hasMessageContaining("不存在或已在数据集中");
  }

  @Test
  void examplesNeedTheClearanceOfTheField() {
    shops();
    DatasetSpec d = create("visits", "fct_visit_di");
    FieldSpec shop = d.field("shop").orElseThrow();
    DatasetSpec internal = d.withField(sensitivity(shop, 1));
    var low =
        new io.staffos.common.Scope(TENANT, "w", "sam", ModelingFixture.SAM.roles(), Map.of(), 0);
    JoinFinder finder = new JoinFinder(fx.service, fx.dataSources);
    assertThat(finder.find(TENANT, "visits", internal, "dim_store", low).options())
        .singleElement()
        .satisfies(o -> assertThat(o.examples()).isEmpty());
    DatasetSpec personal = d.withField(sensitivity(shop, 2));
    assertThat(finder.find(TENANT, "visits", personal, "dim_store", low).options()).isEmpty();
  }

  private static FieldSpec sensitivity(FieldSpec f, int level) {
    return new FieldSpec(
        f.key(),
        f.alias(),
        f.column(),
        f.dataType(),
        f.role(),
        f.name(),
        f.description(),
        level,
        f.hidden(),
        f.dimension(),
        f.suspectedSensitive(),
        f.calc());
  }

  @Test
  void aQueryBaseIsComparedToo() {
    shops();
    DatasetSpec d =
        fx.service
            .create(
                TENANT,
                "sam",
                new CreateRequest(
                    "visit_sql",
                    "访问",
                    null,
                    "trade",
                    "warehouse",
                    null,
                    "SELECT dt, shop AS outlet, SUM(visits) AS visits FROM fct_visit_di GROUP BY dt, shop"))
            .draft();
    assertThat(
            new JoinFinder(fx.service, fx.dataSources)
                .find(TENANT, "visit_sql", d, null, ModelingFixture.SAM)
                .options())
        .extracting(JoinOption::baseColumn, JoinOption::table)
        .containsExactly(tuple("outlet", "dim_store"));
  }

  @Test
  void namesAreRelatedByTheWordThatIdentifies() {
    assertThat(JoinFinder.related("province_id", "dim_province", "id")).isTrue();
    assertThat(JoinFinder.related("region_code", "dim_region", "region_code")).isTrue();
    assertThat(JoinFinder.related("id", "dim_weekday", "id")).isFalse();
    assertThat(JoinFinder.related("floor_no", "dim_weekday", "day_no")).isFalse();
  }

  // ------------------------------------------------------------------ similar tables

  @Test
  void copiesOfATableAreShownWithSizeAndDifferences() {
    run(
        "CREATE TABLE fct_traffic_di_bak AS SELECT dt, region_code, channel, page_view"
            + " FROM fct_traffic_di WHERE dt < DATE '2026-12-01'",
        "ALTER TABLE fct_traffic_di_bak ADD COLUMN loaded_by VARCHAR(8)",
        "CREATE TABLE fct_traffic_di_20261130 AS SELECT * FROM fct_traffic_di WHERE dt ="
            + " DATE '2026-11-30'");
    SimilarTables similar = new SimilarTables(fx.dataSources);
    String schema =
        fx.dataSources.tables("*", "warehouse").stream()
            .filter(t -> t.name().equals("fct_traffic_di"))
            .findFirst()
            .orElseThrow()
            .schema();

    var chosen = similar.of(TENANT, "warehouse", schema, "fct_traffic_di");
    assertThat(chosen.copy()).isFalse();
    assertThat(chosen.rows()).isEqualTo(3360);
    assertThat(chosen.latest()).isEqualTo("2026-12-14");
    assertThat(chosen.total()).isEqualTo(2);
    assertThat(chosen.tables())
        .extracting(SimilarTables.Similar::name, SimilarTables.Similar::copy)
        .containsExactly(tuple("fct_traffic_di_20261130", true), tuple("fct_traffic_di_bak", true));
    var bak = chosen.tables().get(1);
    assertThat(bak.latest()).isEqualTo("2026-11-30");
    assertThat(bak.extra()).containsExactly("loaded_by");
    assertThat(bak.missing()).containsExactly("visitor_cnt", "bounce_cnt", "visitor_phone");

    var backup = similar.of(TENANT, "warehouse", schema, "fct_traffic_di_bak");
    assertThat(backup.copy()).isTrue();
    assertThat(backup.tables().getFirst().name()).isEqualTo("fct_traffic_di");
    assertThat(backup.tables().getFirst().copy()).isFalse();
    // 共用日期、省份和渠道的两张事实表不算相似。
    assertThat(similar.of(TENANT, "warehouse", schema, "fct_trade_di").tables()).isEmpty();
  }

  @Test
  void suffixesAreTakenOffNames() {
    assertThat(SimilarTables.stem("Orders_BAK_20240101")).isEqualTo("orders");
    assertThat(SimilarTables.stem("orders_v2")).isEqualTo("orders");
    assertThat(SimilarTables.stem("orders20240101")).isEqualTo("orders");
    assertThat(SimilarTables.stem("fct_threshold")).isEqualTo("fct_threshold");
    assertThat(SimilarTables.close(meta("a_old", "x", "y", "z"), List.of(meta("a", "p", "q"))))
        .isEmpty();
  }

  private static TableMeta meta(String name, String... columns) {
    return new TableMeta(
        "",
        name,
        "TABLE",
        null,
        List.of(columns).stream()
            .map(c -> new TableMeta.Column(c, "VARCHAR", true, false, null))
            .toList());
  }

  // ------------------------------------------------------------------ changed data

  private static final class MemoryReviews implements ReviewStore {
    final Map<String, ReviewState> states = new HashMap<>();

    @Override
    public Optional<ReviewState> find(String dataset) {
      return Optional.ofNullable(states.get(dataset));
    }

    @Override
    public List<ReviewState> list() {
      return List.copyOf(states.values());
    }

    @Override
    public void save(ReviewState state) {
      states.put(state.dataset(), state);
    }
  }

  private Instant now = fx.clock.instant();
  private final MemoryReviews states = new MemoryReviews();
  private final List<List<Finding>> notices = new ArrayList<>();

  private DatasetReviews reviews() {
    Clock clock =
        new Clock() {
          @Override
          public java.time.ZoneId getZone() {
            return ModelingFixture.ZONE;
          }

          @Override
          public Clock withZone(java.time.ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return now;
          }
        };
    return new DatasetReviews(
        fx.service, fx.store, fx.dataSources, states, (d, fresh) -> notices.add(fresh), clock);
  }

  /** A published dataset with its own dimension 品类 whose values were collected. */
  private DatasetSpec publishStock() {
    run(
        "CREATE TABLE fct_stock_di (dt DATE, kind VARCHAR(8), code VARCHAR(8), qty INT)",
        "INSERT INTO fct_stock_di VALUES (DATE '2026-12-01', '服饰', '1', 5),"
            + " (DATE '2026-12-02', '数码', '2', 6)");
    DatasetSpec d = create("stock", "fct_stock_di");
    String dim = d.field("kind").orElseThrow().dimension();
    DatasetSpec named = d.mapDimension(dim, x -> x.withValues(List.of(value("服饰"), value("数码"))));
    fx.service.save(TENANT, "sam", "stock", named, 0);
    fx.service.publish(TENANT, "sam", "stock", 1);
    return named;
  }

  private static ValueSpec value(String v) {
    return new ValueSpec(v, List.of());
  }

  @Test
  void newValuesAndChangedTypesAreReportedOnceUntilHandled() {
    DatasetSpec d = publishStock();
    DatasetReviews reviews = reviews();
    assertThat(reviews.tick()).isEqualTo(1);
    assertThat(reviews.get(TENANT, "stock").findings()).isEmpty();
    assertThat(notices).isEmpty();
    assertThat(reviews.tick()).isZero();

    run(
        "INSERT INTO fct_stock_di VALUES (DATE '2026-12-03', '食品', '3', 7)",
        "ALTER TABLE fct_stock_di ALTER COLUMN code SET DATA TYPE INT");
    now = now.plus(Duration.ofDays(1));
    assertThat(reviews.tick()).isEqualTo(1);
    List<Finding> open = reviews.get(TENANT, "stock").findings();
    assertThat(open)
        .extracting(Finding::kind, Finding::target, Finding::now)
        .containsExactly(
            tuple(Kind.TYPE, "code", "INTEGER"),
            tuple(Kind.VALUE, d.field("kind").orElseThrow().dimension(), "食品"));
    assertThat(reviews.open(TENANT)).containsExactly(Map.entry("stock", 2));
    assertThat(reviews.open("other")).isEmpty();
    assertThat(notices).hasSize(1);

    now = now.plus(Duration.ofDays(1));
    reviews.tick();
    assertThat(notices).as("同一处变化只通知一次").hasSize(1);

    // 类型变化选择忽略，新取值加入草稿后不再提示。
    reviews.ignore(TENANT, "stock", List.of(open.getFirst().id(), "TYPE|unknown|X"));
    assertThat(states.find("stock").orElseThrow().ignored()).hasSize(1);
    DatasetRecord r = fx.store.find("stock").orElseThrow();
    String dim = d.field("kind").orElseThrow().dimension();
    fx.service.save(
        TENANT,
        "sam",
        "stock",
        r.draft()
            .mapDimension(dim, x -> x.withValues(List.of(value("服饰"), value("数码"), value("食品")))),
        r.version());
    assertThat(reviews.get(TENANT, "stock").findings()).isEmpty();
    now = now.plus(Duration.ofDays(1));
    reviews.tick();
    assertThat(reviews.get(TENANT, "stock").findings()).isEmpty();
  }

  @Test
  void anUnreadableTableKeepsEarlierFindingsAndIsTriedAgain() {
    publishStock();
    run("INSERT INTO fct_stock_di VALUES (DATE '2026-12-03', '食品', '3', 7)");
    DatasetReviews reviews = reviews();
    reviews.tick();
    assertThat(reviews.get(TENANT, "stock").findings()).hasSize(1);
    Instant checked = states.find("stock").orElseThrow().checkedAt();

    db.execute("ALTER TABLE fct_stock_di RENAME TO gone");
    now = now.plus(Duration.ofDays(1));
    reviews.tick();
    assertThat(reviews.get(TENANT, "stock").findings()).hasSize(1);
    assertThat(states.find("stock").orElseThrow().checkedAt()).isEqualTo(checked);
    assertThatThrownBy(() -> reviews.checkNow(TENANT, "stock")).hasMessageContaining("没有完成");
    assertThat(reviews.tick()).isZero();
    now = now.plus(Duration.ofHours(1));
    assertThat(reviews.tick()).isEqualTo(1);
    assertThat(notices).hasSize(1);
  }

  @Test
  void longValueListsAndForeignDatasetsAreNotReviewed() {
    DatasetSpec d = publishStock();
    IntStream.range(0, 250)
        .forEach(i ->
            db.update("INSERT INTO fct_stock_di VALUES (DATE '2026-12-03', ?, '1', 1)", "k" + i));
    DatasetReviews reviews = reviews();
    reviews.tick();
    assertThat(d.dimensions()).isNotEmpty();
    assertThat(reviews.get(TENANT, "stock").findings()).isEmpty();
    assertThat(reviews.get("other", "stock").checkedAt()).isNull();
    assertThatThrownBy(() -> reviews.checkNow("other", "stock")).hasMessageContaining("不存在");
  }

  // ------------------------------------------------------------------ drafted texts

  private final List<String> prompts = new ArrayList<>();

  private DescriptionDrafts drafts(String reply, List<String> taken) {
    return new DescriptionDrafts(
        fx.service,
        fx.dataSources,
        fx.semantics,
        scope ->
            Optional.of((system, user) -> {
              prompts.add(user);
              return reply;
            }),
        (candidate, terms, steward) -> {
          assertThat(terms).allMatch(t -> candidate.dimension(t.target()).isPresent());
          return terms.stream()
              .map(t ->
                  new Checked(
                      taken.contains(t.text()) ? List.of("「" + t.text() + "」已经用于别处") : List.of(),
                      List.of()))
              .toList();
        },
        fx.clock);
  }

  private DatasetSpec items() {
    run(
        "CREATE TABLE fct_item_di (dt DATE, kind VARCHAR(8), qty INT, buyer_mark VARCHAR(16),"
            + " visitor_phone VARCHAR(16))",
        "COMMENT ON COLUMN fct_item_di.kind IS '商品大类'",
        "COMMENT ON COLUMN fct_item_di.buyer_mark IS '买家身份证号'",
        "INSERT INTO fct_item_di VALUES (DATE '2026-12-01', '机密样本', 1, '3101', '139')");
    return create("items", "fct_item_di");
  }

  @Test
  void onlyNamesAndCommentsOfHarmlessColumnsReachTheModel() {
    DatasetSpec d = items();
    String reply =
        """
        好的：{"fields":[
          {"key":"kind","description":" 商品所属的\\n大类 ","synonyms":["品类","商品大类","类目","品类"]},
          {"key":"qty","description":"件数","synonyms":["数量"]},
          {"key":"visitor_phone","description":"不应出现","synonyms":[]},
          {"key":"made_up","description":"不存在","synonyms":[]}]}
        """;
    var result = drafts(reply, List.of("类目")).draft(TENANT, "items", d, ModelingFixture.SAM);

    assertThat(prompts).hasSize(1);
    assertThat(prompts.getFirst())
        .contains("商品大类", "kind", "fct_item_di")
        .doesNotContain("机密样本", "buyer_mark", "身份证", "phone", "3101");
    assertThat(result.withheld()).hasSize(2);
    assertThat(result.sent()).isEqualTo(3);
    assertThat(result.drafts())
        .extracting(DescriptionDrafts.Draft::field, DescriptionDrafts.Draft::description)
        .containsExactly(tuple("kind", "商品所属的 大类"), tuple("qty", "件数"));
    // 度量没有自己的维度，不生成同义词；与已有名称相同的叫法去掉。
    assertThat(result.drafts().get(1).synonyms()).isEmpty();
    assertThat(result.drafts().getFirst().synonyms())
        .extracting(DescriptionDrafts.DraftWord::text, w -> w.blockers().isEmpty())
        .containsExactly(tuple("品类", true), tuple("类目", false));
    assertThat(fx.store.find("items").orElseThrow().draft()).isEqualTo(d);
  }

  @Test
  void anUnusableReplyIsAnErrorAndUncheckedSynonymsAreDropped() {
    DatasetSpec d = items();
    assertThatThrownBy(
            () -> drafts("抱歉，我不能回答", List.of()).draft(TENANT, "items", d, ModelingFixture.SAM))
        .hasMessageContaining("没有返回可用的结果");
    DescriptionDrafts failing =
        new DescriptionDrafts(
            fx.service,
            fx.dataSources,
            fx.semantics,
            scope ->
                Optional.of((s, u) ->
                    "{\"fields\":[{\"key\":\"kind\",\"description\":\"大类\",\"synonyms\":[\"品类\"]}]}"),
            (candidate, terms, steward) -> {
              throw new BiException(io.staffos.common.ErrorCode.QUERY_TIMEOUT, "检查用时过长");
            },
            fx.clock);
    var r = failing.draft(TENANT, "items", d, ModelingFixture.SAM);
    assertThat(r.note()).contains("无法检查同义词");
    assertThat(r.drafts()).singleElement().satisfies(x -> assertThat(x.synonyms()).isEmpty());
  }

  @Test
  void manyFieldsGoInBatchesAndWrittenOnesAreLeftAlone() {
    StringBuilder ddl = new StringBuilder("CREATE TABLE fct_wide (dt DATE");
    IntStream.range(0, 70).forEach(i -> ddl.append(", m").append(i).append(" INT"));
    run(ddl.append(")").toString());
    DatasetSpec d = create("wide", "fct_wide");
    FieldSpec m0 = d.field("m0").orElseThrow();
    DatasetSpec written =
        d.withField(
            new FieldSpec(
                m0.key(),
                m0.alias(),
                m0.column(),
                m0.dataType(),
                m0.role(),
                m0.name(),
                "已有说明",
                0,
                false,
                null,
                false,
                null));
    var r =
        drafts("{\"fields\":[]}", List.of()).draft(TENANT, "wide", written, ModelingFixture.SAM);
    assertThat(prompts).hasSize(4).noneMatch(p -> p.contains("\"m0\""));
    assertThat(r.sent()).isEqualTo(60);
    assertThat(r.remaining()).isEqualTo(10);
  }

  @Test
  void rulesOnlyTenantsAreToldToConfigureAModel() {
    DatasetSpec d = items();
    DescriptionDrafts none =
        new DescriptionDrafts(
            fx.service,
            fx.dataSources,
            fx.semantics,
            scope -> Optional.empty(),
            (c, t, s) -> List.of(),
            fx.clock);
    assertThatThrownBy(() -> none.draft(TENANT, "items", d, ModelingFixture.SAM))
        .hasMessageContaining("没有可用的分析模型");
  }
}
