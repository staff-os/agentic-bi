package io.staffos.modeling;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.KeyMetadata;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.JoinType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** 首先限定同一数据源与模式，再根据声明、已有模型和结构发现候选。数据命中本身不构成关联依据。 */
final class RelationFinder {
    private static final Vocabulary LEXICON = Vocabulary.of("naming");
    static final Vocabulary RELATIONS = Vocabulary.of("relations");
    private static final Vocabulary MODEL = Vocabulary.of("modeling");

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

    record Scan(List<AutoModeler.Relation> relations, boolean complete) {}

    Scan find(List<String> warnings, Runnable checkpoint) {
        if (!metadata.current() || ambiguous.contains(lower(base.name()))) {
            warnings.add("主表元数据已变化、表名有歧义或驱动缺少键元数据，请先同步并确认模式。");
            return new Scan(List.of(), false);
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
            checkpoint.run();
            out.add(inspect(candidate, checkpoint));
        }
        return new Scan(List.copyOf(out), out.size() == candidates.size());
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
        return !a.equals(b) && version(a) && version(b);
    }

    static boolean version(String token) {
        return RELATIONS.is("table.version", token) || token.matches("v[0-9]+");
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
        String name = lower(t.name());
        var first = name.split("_", 2);
        if (first.length == 2 && version(first[0])) {
            name = first[1];
        }
        var prefix = name.split("_", 2);
        if (prefix.length == 2 && RELATIONS.is("table.fact", prefix[0])) {
            return List.of();
        }
        boolean dimension =
                prefix.length == 2
                        && (MODEL.is("table.dimension", prefix[0])
                                || RELATIONS.is("table.reference", prefix[0]));
        String entity = singular(dimension ? prefix[1] : name);
        entity = singular(entity.replaceFirst(LEXICON.expand("^({{table.prefix}})_"), ""));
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
        return matchingKeys(t, entity, dimension, keys);
    }

    private List<Proposal> matchingKeys(
            TableMeta t, String entity, boolean dimension, List<String> keys) {
        var pairs = new ArrayList<KeyPair>();
        boolean related = false;
        for (String key : keys) {
            String stem = EntityIdentity.stem(key);
            String from = key;
            if (MODEL.is("key.reference", key)) {
                from = entity + "_" + key;
            }
            if (!has(base, from)) {
                continue;
            }
            pairs.add(new KeyPair(from, key));
            if ((stem.equals(entity) || MODEL.is("key.reference", key))
                    && !MODEL.is("role.identifier", from)
                    && !RELATIONS.is("field.category", IdentifierWords.of(from).last())) {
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
            var words = IdentifierWords.of(c.name());
            boolean reference =
                    words.tokens().size() > 1 && MODEL.is("key.reference", words.last());
            boolean named = reference && EntityIdentity.stem(c.name()).endsWith("_" + entity);
            var label = FieldNames.remarks(base, c.name());
            String said = FieldNames.entity(label);
            boolean commented =
                    reference
                            && noun.length() >= 2
                            && !MODEL.is("entity.generic", noun)
                            && !MODEL.is("role.generic", noun)
                            && !said.equals(label)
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
        return entity.length() >= 3 && !entity.matches(LEXICON.alternatives("table.role"));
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

    /** 展示文案与执行资格分开，翻译或调整说明不得改变关联决策。 */
    private record Problem(String status, String reason) {
        static Problem review(String reason) {
            return new Problem("REVIEW", "需核实：" + reason);
        }

        static Problem blocked(String reason) {
            return new Problem("BLOCKED", reason);
        }
    }

    private AutoModeler.Relation inspect(Proposal proposal, Runnable checkpoint) {
        long begin = System.nanoTime();
        var target = proposal.target();
        var keys = proposal.pairs();
        String id = Hashing.shortSha256(target.name() + "|" + keys);
        KeyMetadata live = sources.keys(tenant, source.key(), target);
        var problem = invalid(proposal, live);
        JoinCheck check = null;
        if (problem == null) {
            checkpoint.run();
            check = probe(sources, tenant, source.key(), base.name(), target.name(), keys);
            problem = qualityIssue(check);
        }
        if (problem == null && !proposal.strong()) {
            problem = Problem.review("缺少主键或业务角色依据，不能仅凭同名或样本匹配确定关联");
        }
        boolean ready = problem == null;
        String status = problem == null ? "READY" : problem.status();
        String basis =
                switch (proposal.origin()) {
                    case FOREIGN_KEY -> "数据库外键";
                    case PUBLISHED -> "同域已发布模型";
                    case STRUCTURE -> "表名、列名与键结构";
                };
        boolean extension = cardinality(metadata.primary(), keys) == Cardinality.ONE_TO_ONE;
        String role = extension ? "一对一扩展" : "多对一维表";
        if (!ready) {
            role = "候选关联";
        }
        String proof =
                ready
                        ? RelationStamp.issue(
                                source, base, metadata, target, live, keys, soleForeign(proposal))
                        : "";
        return new AutoModeler.Relation(
                id,
                target.name(),
                role,
                keys,
                basis,
                status,
                problem == null ? "目标键唯一，样本全部匹配，建议左关联" : problem.reason(),
                check != null && check.completed(),
                check != null && check.lookupUnique(),
                check == null ? 0 : check.sampledRows(),
                check == null ? 0 : check.matchedRows(),
                check == null ? 0 : check.nullRows(),
                elapsed(begin),
                proof);
    }

    static Cardinality cardinality(List<String> primary, List<KeyPair> keys) {
        var from = keys.stream().map(KeyPair::baseColumn).toList();
        boolean whole =
                !primary.isEmpty()
                        && from.size() == primary.size()
                        && from.containsAll(primary.stream().map(RelationFinder::lower).toList());
        return whole ? Cardinality.ONE_TO_ONE : Cardinality.MANY_TO_ONE;
    }

    private boolean verifiedReference(Proposal proposal, KeyMetadata live) {
        return ModelConcepts.referenceShape(proposal.target())
                && soleForeign(proposal)
                && live.foreign().isEmpty()
                && !live.primary().isEmpty();
    }

    private @Nullable Problem invalid(Proposal proposal, KeyMetadata live) {
        var target = proposal.target();
        if (!live.current()) {
            return Problem.review("维表结构发生变化或元数据不可用");
        }
        if (temporal(target) || temporal(base)) {
            return Problem.review("历史表需要有效期条件，不能直接等值关联");
        }
        if (ModelConcepts.bridge(base)
                || ModelConcepts.bridge(target) && !verifiedReference(proposal, live)) {
            return Problem.blocked("桥表可能形成多对多，请先独立建模");
        }
        if (!"TABLE".equals(target.type()) || !"TABLE".equals(base.type())) {
            return Problem.review("视图的键约束不明确");
        }
        var pairs = proposal.pairs();
        if (proposal.origin() != Origin.FOREIGN_KEY && referencesAnotherRole(pairs)) {
            return Problem.review("主表键已声明其他关联，不能以同名列替代");
        }
        if (pairs.isEmpty() || pairs.size() > 8) {
            return Problem.blocked("键数量超出探测范围");
        }
        return validatePairs(proposal, live);
    }

    private @Nullable Problem validatePairs(Proposal proposal, KeyMetadata live) {
        var pairs = proposal.pairs();
        var target = proposal.target();
        var right = pairs.stream().map(KeyPair::lookupColumn).collect(Collectors.toSet());
        var pk = live.primary().stream().map(RelationFinder::lower).collect(Collectors.toSet());
        if (right.size() != pairs.size()
                || pairs.stream().map(KeyPair::baseColumn).distinct().count() != pairs.size()) {
            return Problem.blocked("关联键重复");
        }
        if (proposal.origin() == Origin.FOREIGN_KEY
                && !RelationStamp.complete(target, live.primary())) {
            return Problem.review("缺少可信的主键元数据，请核实完整关联键");
        }
        if (!pk.isEmpty() && !pk.equals(right)) {
            return Problem.blocked("缺少完整主键，不能只用复合键的一部分");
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
    static boolean temporal(TableMeta table) {
        return ModelConcepts.historical(table.name())
                || RELATIONS
                        .pattern("table.history")
                        .matcher(java.util.Objects.toString(table.remarks(), ""))
                        .find()
                || table.columns().stream()
                        .anyMatch(c ->
                                lower(c.name())
                                                .matches(
                                                        RELATIONS.expand(
                                                                "(?:.*_)?(?:{{period.constraint}})_(?:{{period.bound}})(?:_(?:{{period.qualifier}}))?"))
                                        || ColumnComment.of(c.remarks())
                                                .name()
                                                .matches(
                                                        LEXICON.expand(
                                                                ".*(?:{{table.validity}})$")));
    }

    private boolean referencesAnotherRole(List<KeyPair> pairs) {
        Set<String> columns = pairs.stream().map(KeyPair::baseColumn).collect(Collectors.toSet());
        return metadata.foreign().stream()
                .flatMap(f -> f.keys().stream())
                .anyMatch(pair -> columns.contains(lower(pair.from())));
    }

    private @Nullable Problem pairProblem(TableMeta t, KeyPair k) {
        var a = column(base, k.baseColumn());
        var b = column(t, k.lookupColumn());
        if (a == null || b == null) {
            return Problem.blocked("键列缺失或标识不支持");
        }
        if (ModelConcepts.sensitive(a)
                || ModelConcepts.sensitive(b)
                || draft.fields().stream()
                        .anyMatch(f ->
                                f.alias().equals(draft.base().alias())
                                        && f.column().equalsIgnoreCase(a.name())
                                        && (f.sensitivity() >= 2 || f.suspectedSensitive()))) {
            return Problem.blocked("受保护列不参与自动关联");
        }
        if (!compatible(a.dataType(), b.dataType())) {
            return Problem.blocked("关联列的类型不兼容");
        }
        if (RELATIONS.is("field.category", IdentifierWords.of(EntityIdentity.stem(a.name())).last())
                || lower(a.dataType()).matches("bool.*|bit")) {
            return Problem.review("状态或标记列容易偶然命中");
        }
        return null;
    }

    private TableMeta.@Nullable Column column(TableMeta table, String name) {
        var matches =
                table.columns().stream()
                        .filter(c ->
                                FieldInference.usableColumn(c.name(), source.type())
                                        .filter(name::equals)
                                        .isPresent())
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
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
        var issue = qualityIssue(c);
        return issue == null ? null : issue.reason();
    }

    private static @Nullable Problem qualityIssue(JoinCheck c) {
        if (!c.completed()) {
            return Problem.review("检查超时或未完成");
        }
        if (!c.lookupUnique()) {
            return Problem.blocked("目标键不唯一，关联会重复主表行并放大指标");
        }
        if (c.sampledRows() == 0) {
            return Problem.review("没有可用于验证的主表数据");
        }
        if (c.nullRows() > 0) {
            return Problem.review("主表样本存在空键，左关联将产生空维度");
        }
        if (c.matchedRows() != c.sampledRows()) {
            return Problem.review("部分主表行找不到目标记录，内关联会丢失数据");
        }
        return null;
    }

    /** 只有指向同一目标且角色唯一的声明外键可以跨来源表比较角色。旧摘要仍能复验。 */
    static final String DECLARED = RelationStamp.DECLARED;

    private boolean soleForeign(Proposal proposal) {
        return proposal.origin() == Origin.FOREIGN_KEY
                && metadata.foreign().stream()
                                .filter(f -> f.table().equalsIgnoreCase(proposal.target().name()))
                                .count()
                        == 1;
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
        String proof = join.evidence();
        if (proof == null
                || !join.cardinality().equals(cardinality(metadata.primary(), join.keys()))) {
            return false;
        }
        boolean declared = proof.startsWith(DECLARED);
        if (!RelationStamp.matches(proof, source, base, metadata, t, live, join.keys(), declared)) {
            return false;
        }
        return propose(t).stream()
                .anyMatch(p ->
                        p.strong()
                                && (!declared || soleForeign(p))
                                && p.pairs().equals(join.keys())
                                && invalid(p, live) == null);
    }
}
