package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.KeyMetadata;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.JoinType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 首先限定同一数据源与模式，再根据声明、已有模型和结构发现候选。数据命中本身不构成关联依据。 */
final class RelationFinder {
    private static final int MAX_CANDIDATES = 8;
    private static final long MAX_MS = 8000;
    private final String tenant;
    private final DataSourceService sources;
    private final DataSourceRecord source;
    private final DatasetSpec draft;
    private final TableMeta base;
    private final KeyMetadata metadata;
    private final List<TableMeta> tables;
    private final List<JoinSpec> approved;
    private final Set<String> ambiguous;
    private final long start = System.nanoTime();

    RelationFinder(
            String tenant,
            DataSourceService sources,
            DataSourceRecord source,
            DatasetSpec draft,
            TableMeta base,
            KeyMetadata metadata,
            List<TableMeta> tables,
            List<DatasetSpec> published) {
        this.tenant = tenant;
        this.sources = sources;
        this.source = source;
        this.draft = draft;
        this.base = base;
        this.metadata = metadata;
        this.tables = tables;
        this.approved =
                published.stream()
                        .filter(d ->
                                d.domain().equals(draft.domain())
                                        && d.dataSource().equals(source.key())
                                        && !d.base().customSql()
                                        && d.base().table().equals(base.name()))
                        .flatMap(d -> d.joins().stream())
                        .filter(j -> j.cardinality() != Cardinality.ONE_TO_MANY)
                        .toList();
        var names = new HashSet<String>();
        this.ambiguous = new HashSet<>();
        for (var t : tables) {
            if (!names.add(lower(t.name()))) {
                ambiguous.add(lower(t.name()));
            }
        }
    }

    enum Origin {
        FOREIGN_KEY,
        PUBLISHED,
        STRUCTURE
    }

    private record Proposal(TableMeta target, List<KeyPair> pairs, Origin origin, boolean strong) {}

    List<AutoModeler.Relation> find(List<String> warnings) {
        if (!metadata.current() || ambiguous.contains(lower(base.name()))) {
            warnings.add("主表元数据已变化、表名有歧义或驱动缺少键元数据，请先同步并确认模式。");
            return List.of();
        }
        var selected = draft.joins().stream().map(JoinSpec::table).collect(Collectors.toSet());
        var candidates =
                tables.stream()
                        .filter(t -> !selected.contains(t.name()) && eligible(t))
                        .flatMap(t -> propose(t).stream())
                        .sorted(
                                Comparator.comparing(Proposal::origin)
                                        .thenComparing(p -> !p.strong())
                                        .thenComparing(p -> p.target().name()))
                        .toList();
        if (candidates.size() > MAX_CANDIDATES) {
            warnings.add("候选较多，本次仅检查证据最充分的前 8 条。");
        }
        var out = new ArrayList<AutoModeler.Relation>();
        for (var candidate : candidates.stream().limit(MAX_CANDIDATES).toList()) {
            if (elapsed(start) > MAX_MS) {
                warnings.add("已达探测时间预算，剩余候选未检查。");
                break;
            }
            out.add(inspect(candidate));
        }
        return List.copyOf(out);
    }

    private boolean eligible(TableMeta t) {
        return !base.name().equalsIgnoreCase(t.name())
                && t.schema().equals(base.schema())
                && !ambiguous.contains(lower(t.name()))
                && SpecValidator.safeTable(t.name(), source.type())
                && !differentFamily(base.name(), t.name());
    }

    private static boolean differentFamily(String left, String right) {
        String a = lower(left).split("_")[0];
        String b = lower(right).split("_")[0];
        return !a.equals(b) && a.matches("old|new|v[0-9]+") && b.matches("old|new|v[0-9]+");
    }

    private static String lower(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private List<Proposal> propose(TableMeta t) {
        var declared =
                metadata.foreign().stream()
                        .filter(f -> f.table().equals(t.name()))
                        .map(f ->
                                new Proposal(
                                        t,
                                        f.keys().stream()
                                                .map(k ->
                                                        new KeyPair(lower(k.from()), lower(k.to())))
                                                .toList(),
                                        Origin.FOREIGN_KEY,
                                        true))
                        .toList();
        if (!declared.isEmpty()) {
            return declared;
        }
        var reused =
                approved.stream()
                        .filter(j -> t.name().equals(j.table()))
                        .map(j -> new Proposal(t, j.keys(), Origin.PUBLISHED, true))
                        .distinct()
                        .toList();
        if (!reused.isEmpty()) {
            return reused;
        }
        return inferred(t);
    }

    private List<Proposal> inferred(TableMeta t) {
        String name = lower(t.name()).replaceFirst("^(old_|new_|v[0-9]+_)", "");
        String entity = singular(name.replaceFirst("^(dim_|d_|ref_)", ""));
        boolean dimension = !entity.equals(singular(name));
        // 没有维表前缀时，去掉常见的库表前缀再比较对象名称。
        entity = singular(entity.replaceFirst("^(t|tb|tbl|base|sys|md|mst|bas)_", ""));
        if (name.matches("(fct|fact|ods|dwd|dws)_.*")) {
            return List.of();
        }
        List<String> keys =
                t.columns().stream()
                        .filter(TableMeta.Column::primaryKey)
                        .map(c -> lower(c.name()))
                        .toList();
        if (keys.isEmpty()) {
            if (!dimension && !ModelConcepts.bridge(t)) {
                return List.of();
            }
            var same = FieldInference.suggestKeys(base, t);
            return same.isEmpty()
                    ? List.of()
                    : List.of(new Proposal(t, same, Origin.STRUCTURE, false));
        }
        var pairs = new ArrayList<KeyPair>();
        boolean related = false;
        for (String key : keys) {
            String stem = key.replaceFirst("_(id|code|key|no)$", "");
            String from = key;
            if (key.matches("id|code|key|no")) {
                from = entity + "_" + key;
            }
            if (!has(base, from)) {
                continue;
            }
            pairs.add(new KeyPair(from, key));
            if ((stem.equals(entity)
                            || from.equals(entity + "_id")
                            || from.equals(entity + "_code"))
                    && !from.matches("id|code|type|status|flag|.*_status|.*_flag")) {
                related = true;
            }
        }
        // 单列主键以对象命名（station.station_id，或主表的 station_id 指向 station.id）时，名称已说明指向哪张表。
        boolean single = keys.size() == 1 && specific(entity);
        var out = new ArrayList<Proposal>();
        if (!pairs.isEmpty() && (dimension || related)) {
            out.add(
                    new Proposal(
                            t,
                            List.copyOf(pairs),
                            Origin.STRUCTURE,
                            related && (dimension || single)));
        }
        if (single) {
            out.addAll(roles(t, entity, keys.getFirst(), pairs));
        }
        return List.copyOf(out);
    }

    /** 同一张维表的其他角色：from_city_id 指向 city，或者两列注释写的是同一个业务标识。 */
    private List<Proposal> roles(TableMeta t, String entity, String key, List<KeyPair> direct) {
        String noun = FieldNames.entity(FieldNames.remarks(t, key));
        var out = new ArrayList<Proposal>();
        for (var c : base.columns()) {
            String from = lower(c.name());
            if (direct.stream().anyMatch(p -> p.baseColumn().equals(from)) || c.primaryKey()) {
                continue;
            }
            boolean named =
                    from.matches(
                            ".+_" + java.util.regex.Pattern.quote(entity) + "_(id|code|key|no)");
            String said = FieldNames.entity(FieldNames.remarks(base, c.name()));
            boolean commented =
                    from.matches(".*_(id|code|key|no)")
                            && noun.length() >= 2
                            && noun.matches(".*\\p{IsHan}.*")
                            && said.equals(noun)
                            && only(noun, t);
            if (named || commented) {
                out.add(new Proposal(t, List.of(new KeyPair(from, key)), Origin.STRUCTURE, true));
            }
        }
        return out;
    }

    /** 注释写着同一标识的主键只有一张表有时，才能据此确定目标。 */
    private boolean only(String noun, TableMeta target) {
        return tables.stream()
                .filter(t -> t.schema().equals(target.schema()))
                .filter(t ->
                        t.columns().stream()
                                .filter(TableMeta.Column::primaryKey)
                                .anyMatch(c ->
                                        FieldNames.entity(FieldNames.remarks(t, c.name()))
                                                .equals(noun)))
                .allMatch(target::equals);
    }

    private static boolean specific(String entity) {
        return entity.length() >= 3
                && !entity.matches("type|status|flag|code|dict|config|log|record");
    }

    private static String singular(String name) {
        return name.replaceFirst("ies$", "y").replaceFirst("(?<!s)s$", "");
    }

    /** 尚未使用、名称和键结构都支持的关联。只看元数据，不读取业务数据。 */
    List<TableMeta> unused() {
        if (!metadata.current() || ambiguous.contains(lower(base.name()))) {
            return List.of();
        }
        var selected = draft.joins().stream().map(JoinSpec::table).collect(Collectors.toSet());
        return tables.stream()
                .filter(t -> !selected.contains(t.name()) && eligible(t))
                .filter(t -> propose(t).stream().anyMatch(Proposal::strong))
                .toList();
    }

    private static boolean has(TableMeta table, String key) {
        return table.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(key));
    }

    private static long elapsed(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanos);
    }

    private AutoModeler.Relation inspect(Proposal proposal) {
        long begin = System.nanoTime();
        var target = proposal.target();
        var keys = proposal.pairs();
        String id = Hashing.shortSha256(target.name() + "|" + keys);
        KeyMetadata live = sources.keys(tenant, source.key(), target);
        var problem = invalid(proposal, live);
        JoinCheck check = null;
        if (problem == null) {
            check = probe(sources, tenant, source.key(), base.name(), target.name(), keys);
            problem = quality(check);
        }
        if (problem == null && !proposal.strong()) {
            problem = "需核实：缺少主键或业务角色依据，不能仅凭同名或样本匹配确定关联";
        }
        boolean ready = problem == null;
        String status = ready ? "READY" : problem.startsWith("需核实") ? "REVIEW" : "BLOCKED";
        String basis =
                switch (proposal.origin()) {
                    case FOREIGN_KEY -> "数据库外键";
                    case PUBLISHED -> "同域已发布模型";
                    case STRUCTURE -> "表名、列名与键结构";
                };
        var from = keys.stream().map(KeyPair::baseColumn).toList();
        boolean extension =
                !metadata.primary().isEmpty()
                        && from.size() == metadata.primary().size()
                        && from.containsAll(
                                metadata.primary().stream().map(RelationFinder::lower).toList());
        String role = extension ? "一对一扩展" : "多对一维表";
        if (!ready) {
            role = "候选关联";
        }
        String proof = ready ? proof(source, base, metadata, target, live, keys) : "";
        return new AutoModeler.Relation(
                id,
                target.name(),
                role,
                keys,
                basis,
                status,
                ready ? "目标键唯一，样本全部匹配，建议左关联" : problem,
                check != null && check.completed(),
                check != null && check.lookupUnique(),
                check == null ? 0 : check.sampledRows(),
                check == null ? 0 : check.matchedRows(),
                check == null ? 0 : check.nullRows(),
                elapsed(begin),
                proof);
    }

    private @Nullable String invalid(Proposal proposal, KeyMetadata live) {
        var target = proposal.target();
        if (!live.current()) {
            return "需核实：维表结构发生变化或元数据不可用";
        }
        if (temporal(target) || temporal(base)) {
            return "需核实：历史表需要有效期条件，不能直接等值关联";
        }
        if (ModelConcepts.bridge(target) || ModelConcepts.bridge(base)) {
            return "桥表可能形成多对多，请先独立建模";
        }
        if (!"TABLE".equals(target.type()) || !"TABLE".equals(base.type())) {
            return "需核实：视图的键约束不明确";
        }
        var pairs = proposal.pairs();
        if (proposal.origin() != Origin.FOREIGN_KEY && referencesAnotherRole(pairs)) {
            return "需核实：主表键已声明其他关联，不能以同名列替代";
        }
        if (pairs.isEmpty() || pairs.size() > 8) {
            return "键数量超出探测范围";
        }
        var right = pairs.stream().map(KeyPair::lookupColumn).collect(Collectors.toSet());
        var pk = live.primary().stream().map(RelationFinder::lower).collect(Collectors.toSet());
        if (right.size() != pairs.size()
                || pairs.stream().map(KeyPair::baseColumn).distinct().count() != pairs.size()) {
            return "关联键重复";
        }
        if (!pk.isEmpty() && !pk.equals(right)) {
            return "缺少完整主键，不能只用复合键的一部分";
        }
        for (var k : pairs) {
            var reason = pairProblem(target, k);
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    /** 任一端存在版本有效期时，等值关联无法证明业务时点归属。 */
    private static boolean temporal(TableMeta table) {
        return ModelConcepts.historical(table.name())
                || table.columns().stream()
                        .anyMatch(c ->
                                lower(c.name())
                                                .matches(
                                                        "(?:.*_)?(?:valid|effective)_(?:from|to|until|start|end)(?:_date|_time|_at)?")
                                        || ColumnComment.of(c.remarks())
                                                .name()
                                                .matches(
                                                        ".*(?:有效期起|有效期止|生效起始日|生效截止日|有效起始时间|有效截止时间)$"));
    }

    private boolean referencesAnotherRole(List<KeyPair> pairs) {
        Set<String> columns = pairs.stream().map(KeyPair::baseColumn).collect(Collectors.toSet());
        return metadata.foreign().stream()
                .flatMap(f -> f.keys().stream())
                .anyMatch(pair -> columns.contains(lower(pair.from())));
    }

    private @Nullable String pairProblem(TableMeta t, KeyPair k) {
        var a = column(base, k.baseColumn());
        var b = column(t, k.lookupColumn());
        if (a == null || b == null) {
            return "键列缺失或标识不支持";
        }
        if (ModelConcepts.sensitive(a)
                || ModelConcepts.sensitive(b)
                || draft.fields().stream()
                        .anyMatch(f ->
                                f.alias().equals(draft.base().alias())
                                        && f.column().equalsIgnoreCase(a.name())
                                        && (f.sensitivity() >= 2 || f.suspectedSensitive()))) {
            return "受保护列不参与自动关联";
        }
        if (!compatible(a.dataType(), b.dataType())) {
            return "关联列的类型不兼容";
        }
        if (lower(a.name()).matches("(.*_)?(flag|status|type)(_(code|id|key|no))?")
                || lower(a.dataType()).matches("bool.*|bit")) {
            return "需核实：状态或标记列容易偶然命中";
        }
        return null;
    }

    private TableMeta.@Nullable Column column(TableMeta table, String name) {
        return table.columns().stream()
                .filter(c ->
                        FieldInference.usableColumn(c.name(), source.type())
                                .filter(name::equals)
                                .isPresent())
                .findFirst()
                .orElse(null);
    }

    private static boolean compatible(String a, String b) {
        String x = lower(a);
        String y = lower(b);
        return x.equals(y)
                || x.matches("int[248]?|integer|bigint|smallint")
                        && y.matches("int[248]?|integer|bigint|smallint");
    }

    static JoinCheck probe(
            DataSourceService sources,
            String tenant,
            String source,
            String base,
            String table,
            List<KeyPair> keys) {
        return sources.inspectJoin(
                tenant,
                source,
                base,
                table,
                keys.stream().map(KeyPair::baseColumn).toList(),
                keys.stream().map(KeyPair::lookupColumn).toList());
    }

    static @Nullable String quality(JoinCheck c) {
        if (!c.completed()) {
            return "需核实：检查超时或未完成";
        }
        if (!c.lookupUnique()) {
            return "目标键不唯一，关联会重复主表行并放大指标";
        }
        if (c.sampledRows() == 0) {
            return "需核实：没有可用于验证的主表数据";
        }
        if (c.nullRows() > 0) {
            return "需核实：主表样本存在空键，左关联将产生空维度";
        }
        if (c.matchedRows() != c.sampledRows()) {
            return "需核实：部分主表行找不到目标记录，内关联会丢失数据";
        }
        return null;
    }

    private static String proof(
            DataSourceRecord source,
            TableMeta base,
            KeyMetadata from,
            TableMeta target,
            KeyMetadata to,
            List<KeyPair> keys) {
        return Hashing.sha256(
                List.of(source.key(), source.version(), base, from, target, to, keys).toString());
    }

    /** 对已采用的自动关联重新核对结构和依据，避免将上一次采样当作持续有效的保证。 */
    boolean matches(JoinSpec join) {
        if (join.type() != JoinType.LEFT
                || join.cardinality() == Cardinality.ONE_TO_MANY
                || !metadata.current()
                || ambiguous.contains(lower(base.name()))) {
            return false;
        }
        var target =
                tables.stream()
                        .filter(t -> t.name().equals(join.table()) && eligible(t))
                        .findFirst();
        if (target.isEmpty()) {
            return false;
        }
        var t = target.get();
        var live = sources.keys(tenant, source.key(), t);
        if (!Objects.equals(join.evidence(), proof(source, base, metadata, t, live, join.keys()))) {
            return false;
        }
        return propose(t).stream()
                .anyMatch(p ->
                        p.strong() && p.pairs().equals(join.keys()) && invalid(p, live) == null);
    }
}
