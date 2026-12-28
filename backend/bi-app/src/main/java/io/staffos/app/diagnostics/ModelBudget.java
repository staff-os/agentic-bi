package io.staffos.app.diagnostics;

import io.staffos.agent.nlq.ModelCallTrace;
import io.staffos.agent.nlq.ModelCallTrace.Blocked;
import io.staffos.agent.nlq.ModelCallTrace.Permit;
import io.staffos.app.diagnostics.ModelMeter.Purpose;
import io.staffos.app.diagnostics.ModelMeter.Target;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 每笔调用独立预留与结算。绝不持有数据库锁等待模型响应。 */
@Service
public class ModelBudget {
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public ModelBudget(JdbcClient db, PlatformTransactionManager manager) {
        this.db = db;
        tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public record BudgetPolicy(
            @NotNull @Min(0) Long revision,
            @NotNull Boolean enabled,
            @NotNull @DecimalMin("0.000001") @Digits(integer = 12, fraction = 6) BigDecimal monthlyLimit,
            @NotNull @Min(1) @Max(100) Integer warnPercent,
            @NotNull @Min(1) @Max(2000000) Integer inputLimit,
            @NotNull @Min(1) @Max(1000000) Integer outputLimit,
            @NotNull Boolean allowRules) {}

    public record BudgetSummary(
            BudgetPolicy policy,
            String period,
            BigDecimal spent,
            BigDecimal reserved,
            BigDecimal remaining,
            long inFlight,
            long settled,
            long unknown,
            long blocked,
            String lastBlock,
            String status) {}

    private record Amounts(
            BigDecimal spent,
            BigDecimal reserved,
            long active,
            long settled,
            long unknown,
            long blocked,
            String reason) {}

    private record Rate(BigDecimal input, BigDecimal output) {
        BigDecimal cost(long in, long out) {
            return input.multiply(BigDecimal.valueOf(in))
                    .add(output.multiply(BigDecimal.valueOf(out)))
                    .movePointLeft(6);
        }
    }

    private static String period(Instant now) {
        return YearMonth.from(now.atZone(ZONE)).toString();
    }

    private static void admin(Scope scope) {
        if (!scope.isAdmin()) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "仅管理员可管理成本预算");
        }
    }

    private BudgetPolicy policy(String tenant, boolean lock) {
        var sql = "SELECT * FROM model_budget WHERE tenant=?";
        return db.sql(lock ? sql + " FOR UPDATE" : sql)
                .param(tenant)
                .query((r, i) ->
                        new BudgetPolicy(
                                r.getLong("revision"),
                                r.getBoolean("enabled"),
                                r.getBigDecimal("monthly_limit"),
                                r.getInt("warn_percent"),
                                r.getInt("input_limit"),
                                r.getInt("output_limit"),
                                r.getBoolean("allow_rules")))
                .optional()
                .orElse(new BudgetPolicy(0L, false, new BigDecimal("100"), 80, 32768, 1024, false));
    }

    private Amounts amounts(String tenant, String key) {
        return db.sql("SELECT * FROM model_budget_period WHERE tenant=? AND period_key=?")
                .params(tenant, key)
                .query((r, i) ->
                        new Amounts(
                                r.getBigDecimal("spent"),
                                r.getBigDecimal("reserved"),
                                r.getLong("in_flight"),
                                r.getLong("settled"),
                                r.getLong("unknown_count"),
                                r.getLong("blocked"),
                                r.getString("last_block")))
                .optional()
                .orElse(new Amounts(BigDecimal.ZERO, BigDecimal.ZERO, 0, 0, 0, 0, ""));
    }

    public BudgetSummary current(Scope scope) {
        admin(scope);
        String tenant = scope.tenant();
        String key = period(Instant.now());
        var row =
                db.sql(
                                """
                                SELECT b.revision,b.enabled,b.monthly_limit,b.warn_percent,b.input_limit,b.output_limit,b.allow_rules,
                                       p.spent,p.reserved,p.in_flight,p.settled,p.unknown_count,p.blocked,p.last_block
                                FROM model_budget b
                                LEFT JOIN model_budget_period p ON p.tenant=b.tenant AND p.period_key=?
                                WHERE b.tenant=?
                                """)
                        .params(key, tenant)
                        .query((r, i) -> {
                            var policy =
                                    new BudgetPolicy(
                                            r.getLong("revision"),
                                            r.getBoolean("enabled"),
                                            r.getBigDecimal("monthly_limit"),
                                            r.getInt("warn_percent"),
                                            r.getInt("input_limit"),
                                            r.getInt("output_limit"),
                                            r.getBoolean("allow_rules"));
                            var spent = r.getBigDecimal("spent");
                            var amounts =
                                    spent == null
                                            ? new Amounts(
                                                    BigDecimal.ZERO,
                                                    BigDecimal.ZERO,
                                                    0,
                                                    0,
                                                    0,
                                                    0,
                                                    "")
                                            : new Amounts(
                                                    spent,
                                                    r.getBigDecimal("reserved"),
                                                    r.getLong("in_flight"),
                                                    r.getLong("settled"),
                                                    r.getLong("unknown_count"),
                                                    r.getLong("blocked"),
                                                    r.getString("last_block"));
                            return new Object[] {policy, amounts};
                        })
                        .optional();
        BudgetPolicy p;
        Amounts a;
        if (row.isPresent()) {
            p = (BudgetPolicy) row.get()[0];
            a = (Amounts) row.get()[1];
        } else {
            p = new BudgetPolicy(0L, false, new BigDecimal("100"), 80, 32768, 1024, false);
            a = amounts(tenant, key);
        }
        BigDecimal used = a.spent.add(a.reserved);
        BigDecimal remaining = p.monthlyLimit.subtract(used).max(BigDecimal.ZERO);
        String status = "NORMAL";
        if (!p.enabled) {
            status = "OFF";
        } else if (a.unknown > 0) {
            status = "UNCERTAIN";
        } else if (remaining.signum() == 0) {
            status = "EXHAUSTED";
        } else if (used.compareTo(
                        p.monthlyLimit.multiply(BigDecimal.valueOf(p.warnPercent)).movePointLeft(2))
                >= 0) {
            status = "WARNING";
        }
        return new BudgetSummary(
                p,
                key,
                a.spent,
                a.reserved,
                remaining,
                a.active,
                a.settled,
                a.unknown,
                a.blocked,
                a.reason,
                status);
    }

    public BudgetSummary update(Scope scope, BudgetPolicy draft) {
        admin(scope);
        String t = scope.tenant();
        try {
            tx.executeWithoutResult(status -> {
                var existing = policy(t, true);
                if (!existing.revision.equals(draft.revision)) {
                    throw conflict();
                }
                var now = Instant.now();
                if (draft.enabled) {
                    var a = amounts(t, period(now));
                    if (draft.monthlyLimit.compareTo(a.spent.add(a.reserved)) < 0) {
                        throw new BiException(ErrorCode.INVALID_REQUEST, "月度上限不能低于已登记和预留金额之和");
                    }
                }
                if (existing.revision == 0) {
                    db.sql(
                                    """
                                    INSERT INTO model_budget(tenant,revision,enabled,monthly_limit,warn_percent,input_limit,output_limit,allow_rules,updated_at)
                                    VALUES (?,1,?,?,?,?,?,?,?)
                                    """)
                            .params(
                                    t,
                                    draft.enabled,
                                    draft.monthlyLimit,
                                    draft.warnPercent,
                                    draft.inputLimit,
                                    draft.outputLimit,
                                    draft.allowRules,
                                    Timestamp.from(now))
                            .update();
                } else {
                    db.sql(
                                    """
                                    UPDATE model_budget SET revision=revision+1,enabled=?,monthly_limit=?,warn_percent=?,input_limit=?,output_limit=?,allow_rules=?,updated_at=?
                                    WHERE tenant=?
                                    """)
                            .params(
                                    draft.enabled,
                                    draft.monthlyLimit,
                                    draft.warnPercent,
                                    draft.inputLimit,
                                    draft.outputLimit,
                                    draft.allowRules,
                                    Timestamp.from(now),
                                    t)
                            .update();
                }
            });
        } catch (DuplicateKeyException ex) {
            throw conflict();
        }
        return current(scope);
    }

    private static BiException conflict() {
        return new BiException(ErrorCode.CONFLICT, "预算已更新，请刷新后重试");
    }

    private record Decision(@Nullable Permit permit, @Nullable Blocked denial) {}

    public @Nullable Permit reserve(Target target, Purpose purpose, int size) {
        if (purpose == Purpose.TEST) {
            return null;
        }
        Decision result;
        try {
            result = Objects.requireNonNull(tx.execute(status -> allocate(target, purpose, size)));
        } catch (RuntimeException ex) {
            throw new Blocked(false, "无法核验模型成本预算，本次未调用模型");
        }
        if (result.denial != null) {
            throw result.denial;
        }
        return result.permit;
    }

    private Decision allocate(Target target, Purpose purpose, int size) {
        String tenant = target.tenant();
        BudgetPolicy p = policy(tenant, true);
        if (!p.enabled) {
            return new Decision(null, null);
        }
        var now = Instant.now();
        String key = period(now);
        db.sql(
                        """
                        INSERT INTO model_budget_period(tenant,period_key)
                        SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM model_budget_period WHERE tenant=? AND period_key=?)
                        """)
                .params(tenant, key, tenant, key)
                .update();
        var a = amounts(tenant, key);
        Rate rate =
                db.sql(
                                """
                                SELECT input_rate,output_rate FROM model_tariff
                                WHERE tenant=? AND version_key=? AND starts_at<=? ORDER BY revision DESC LIMIT 1
                                """)
                        .params(tenant, target.key(), Timestamp.from(now))
                        .query((r, i) -> new Rate(r.getBigDecimal(1), r.getBigDecimal(2)))
                        .optional()
                        .orElse(null);
        if (rate == null) {
            return deny(tenant, key, p, "NO_PRICE", "当前模型版本没有单价");
        }
        if (a.unknown > 0) {
            return deny(tenant, key, p, "UNKNOWN_USAGE", "本月存在未核实用量");
        }
        if (size < 0) {
            return deny(tenant, key, p, "UNBOUNDED", "客户端不支持用量限制");
        }
        if ((long) size + 256 > p.inputLimit) {
            return deny(tenant, key, p, "INPUT_LIMIT", "输入超过单次预算上限");
        }
        int output = purpose == Purpose.EMBEDDING ? 0 : p.outputLimit;
        BigDecimal hold = rate.cost(p.inputLimit, output);
        if (a.spent.add(a.reserved).add(hold).compareTo(p.monthlyLimit) > 0) {
            return deny(tenant, key, p, "LIMIT", "剩余额度不足以预留本次调用");
        }
        String id = UUID.randomUUID().toString();
        db.sql(
                        "INSERT INTO model_budget_hold(id,tenant,period_key,reserved,started_at)"
                                + " VALUES (?,?,?,?,?)")
                .params(id, tenant, key, hold, Timestamp.from(now))
                .update();
        db.sql(
                        "UPDATE model_budget_period SET reserved=reserved+?,in_flight=in_flight+1"
                                + " WHERE tenant=? AND period_key=?")
                .params(hold, tenant, key)
                .update();
        return new Decision(
                new Reservation(tenant, key, id, hold, rate, p.inputLimit, output), null);
    }

    private Decision deny(
            String tenant, String key, BudgetPolicy policy, String reason, String detail) {
        db.sql(
                        "UPDATE model_budget_period SET blocked=blocked+1,last_block=? WHERE"
                                + " tenant=? AND period_key=?")
                .params(reason, tenant, key)
                .update();
        return new Decision(null, new Blocked(policy.allowRules, "模型预算保护：" + detail + "，本次未调用模型"));
    }

    private final class Reservation implements Permit {
        private final String tenant;
        private final String key;
        private final String id;
        private final BigDecimal hold;
        private final Rate rate;
        private final int input;
        private final int output;

        private Reservation(
                String tenant,
                String key,
                String id,
                BigDecimal hold,
                Rate rate,
                int input,
                int output) {
            this.tenant = tenant;
            this.key = key;
            this.id = id;
            this.hold = hold;
            this.rate = rate;
            this.input = input;
            this.output = output;
        }

        public int outputLimit() {
            return output;
        }

        public void finish(ModelCallTrace.Attempt a) {
            try {
                tx.executeWithoutResult(status -> {
                    policy(tenant, true);
                    int changed =
                            db.sql(
                                            "DELETE FROM model_budget_hold WHERE id=? AND tenant=?"
                                                    + " AND period_key=?")
                                    .params(id, tenant, key)
                                    .update();
                    if (changed == 0) {
                        return;
                    }
                    boolean valid = a.input() >= 0 && a.output() >= 0;
                    boolean disputed = !valid || a.input() > input || a.output() > output;
                    BigDecimal actual = valid ? rate.cost(a.input(), a.output()) : BigDecimal.ZERO;
                    db.sql(
                                    """
                                    UPDATE model_budget_period SET spent=spent+?,reserved=reserved-?,in_flight=in_flight-1,settled=settled+?,unknown_count=unknown_count+?
                                    WHERE tenant=? AND period_key=?
                                    """)
                            .params(
                                    actual,
                                    valid ? hold : BigDecimal.ZERO,
                                    valid ? 1 : 0,
                                    disputed ? 1 : 0,
                                    tenant,
                                    key)
                            .update();
                });
            } catch (RuntimeException ex) {
                // 结算失败保留已提交的预留与在途计数，不能让故障重新放出额度或重复调用。
                org.slf4j.LoggerFactory.getLogger(ModelBudget.class).warn("模型预算结算失败，已保留原预留");
            }
        }
    }
}
