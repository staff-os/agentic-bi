package io.staffos.query;

import io.micrometer.observation.ObservationRegistry;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.compile.SemanticCompiler;
import io.staffos.query.demo.DemoModel;
import io.staffos.query.demo.DemoWarehouse;
import io.staffos.query.exec.JdbcQueryExecutor;
import io.staffos.query.gateway.SqlGateway;
import io.staffos.query.result.ResultCache;
import io.staffos.query.result.ResultStore;
import io.staffos.query.time.HolidayCalendar;
import io.staffos.query.time.HolidayText;
import io.staffos.query.time.TimeResolver;
import io.staffos.semantic.service.InMemorySemanticRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.h2.jdbcx.JdbcDataSource;

/** Wires the query engine over an in-memory H2 demo warehouse, anchored on a fixed date. */
final class QueryFixture {
    static final LocalDate ANCHOR = LocalDate.of(2026, 12, 15);
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    final InMemorySemanticRepository semantics;
    final TimeResolver time;
    final PermissionEngine permissions;
    final SemanticCompiler compiler;
    final ResultCache cache;
    final ResultStore store = new ResultStore(100);
    final QueryService service;
    final SqlGateway gateway;
    final JdbcDataSource dataSource;

    QueryFixture() {
        this(io.staffos.query.acl.DatasetPolicies.NONE, m -> m);
    }

    /**
     * A fixture whose engine reads dataset permissions from the given source and runs on a changed
     * demo model.
     */
    QueryFixture(
            io.staffos.query.acl.DatasetPolicies policies,
            java.util.function.UnaryOperator<io.staffos.semantic.model.SemanticModel> model) {
        permissions = new PermissionEngine(policies);
        Clock clock = Clock.fixed(ANCHOR.atTime(10, 0).toInstant(ZoneOffset.ofHours(8)), ZONE);
        semantics = new InMemorySemanticRepository(model.apply(DemoModel.load(ANCHOR)));
        time = new TimeResolver(clock, ZONE, 1, tenant -> holidays());
        compiler = new SemanticCompiler(permissions, time);
        cache = new ResultCache(clock, Duration.ofMinutes(10), 100);
        dataSource = new JdbcDataSource();
        dataSource.setURL(
                "jdbc:h2:mem:wh"
                        + System.identityHashCode(this)
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        DemoWarehouse.load(dataSource, ANCHOR);
        JdbcQueryExecutor executor = new JdbcQueryExecutor(Map.of("warehouse", dataSource));
        service =
                new QueryService(
                        semantics,
                        compiler,
                        executor,
                        cache,
                        store,
                        QueryLimits.DEFAULTS,
                        ObservationRegistry.NOOP);
        gateway = new SqlGateway(semantics, permissions, executor, store, QueryLimits.DEFAULTS);
    }

    /** 2025 and 2026 as announced, written the way an administrator imports them. */
    static HolidayCalendar holidays() {
        List<HolidayCalendar.Day> days = new ArrayList<>();
        for (int year : List.of(2025, 2026)) {
            try {
                days.addAll(
                        HolidayText.parse(
                                year,
                                Files.readString(
                                        Path.of("src/test/resources/holidays/" + year + ".csv"))));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return new HolidayCalendar(Set.of(2025, 2026), days);
    }

    static QueryFixture shared() {
        return Holder.INSTANCE;
    }

    private static final class Holder {
        static final QueryFixture INSTANCE = new QueryFixture();
    }
}
