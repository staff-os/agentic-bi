package io.staffos.app.intelligence;

import io.staffos.app.intelligence.GoalPlans.BoundGoal;
import io.staffos.app.intelligence.GoalPlans.Resolve;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.goal.GoalProgress;
import io.staffos.goal.GoalProgress.Facts;
import io.staffos.query.result.QueryQuality;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** 两个计划版本只读一次实绩。历史时点仅用于选择计划，不声称还原当时的业务数据。 */
@Service
public class GoalProgressService {
    private final GoalPlans plans;
    private final GoalActuals actuals;
    private final Clock clock;
    private final GoalAssurance assurance;

    public GoalProgressService(
            GoalPlans plans, GoalActuals actuals, Clock clock, GoalAssurance assurance) {
        this.plans = plans;
        this.actuals = actuals;
        this.clock = clock;
        this.assurance = assurance;
    }

    public record GoalSelector(String type, @Nullable Instant asOf) {}

    public record ProgressRequest(
            String planId,
            String orgId,
            @Nullable LocalDate throughDate,
            @Nullable Instant knowledgeAt,
            List<GoalSelector> selectors) {}

    public record ProgressEvidence(
            String caliberId,
            String orgRev,
            QueryQuality.Outcome quality,
            QueryQuality.Coverage coverage,
            GoalProgress.Control reconciliation) {}

    public record ProgressRow(
            String selector,
            @Nullable Long revision,
            @Nullable Instant effectiveAt,
            GoalProgress.State state,
            List<GoalProgress.Risk> riskCodes,
            boolean automaticAllowed,
            @Nullable String actual,
            @Nullable String target,
            @Nullable String variance,
            @Nullable String remaining,
            @Nullable String excess,
            @Nullable String attainment,
            @Nullable String plannedToDate,
            @Nullable String paceVariance,
            GoalProgress.@Nullable Pace pace) {}

    public record ProgressResult(
            String planId,
            String orgId,
            String currency,
            String unit,
            @Nullable LocalDate throughDate,
            @Nullable LocalDate dataThrough,
            Instant observedAt,
            ProgressEvidence evidence,
            List<ProgressRow> rows) {}

    public void validate(Scope scope, ProgressRequest request) {
        var now = clock.instant();
        var bound = resolve(scope, selectors(request, now)).getFirst();
        through(
                YearMonth.parse(bound.value().month()),
                LocalDate.ofInstant(now, clock.getZone()),
                request.throughDate());
    }

    public ProgressResult evaluate(Scope scope, ProgressRequest request) {
        for (int attempt = 0; attempt < 2; attempt++) {
            var now = clock.instant();
            var asks = selectors(request, now);
            var versions = resolve(scope, asks);
            var first = versions.getFirst();
            var month = YearMonth.parse(first.value().month());
            LocalDate today = LocalDate.ofInstant(now, clock.getZone());
            var day = through(month, today, request.throughDate());
            var proof = assurance.common(scope, versions, day);
            var read = day == null ? null : actuals.read(first, day, scope);
            if (!versions.equals(resolve(scope, selectors(request, clock.instant())))
                    || read != null && !actuals.current(read, scope)
                    || !proof.equals(assurance.common(scope, versions, day))) {
                continue;
            }
            return result(
                    request,
                    versions,
                    day,
                    read == null ? null : checked(read.facts(), proof, day),
                    proof,
                    clock.instant());
        }
        throw GoalActuals.changed();
    }

    private List<BoundGoal> resolve(Scope scope, List<Resolve> requests) {
        var all = requests.stream().map(r -> plans.binding(scope, r)).toList();
        var first = all.getFirst();
        for (var other : all) {
            if (!first.bindingDigest().equals(other.bindingDigest())
                    || !first.orgRev().equals(other.orgRev())
                    || !first.members().equals(other.members())
                    || !first.value().month().equals(other.value().month())
                    || !first.value().caliberId().equals(other.value().caliberId())) {
                throw GoalActuals.changed();
            }
        }
        return all;
    }

    static @Nullable LocalDate through(
            YearMonth month, LocalDate today, @Nullable LocalDate asked) {
        if (asked != null) {
            if (!month.equals(YearMonth.from(asked)) || asked.isAfter(today)) {
                throw invalid();
            }
            return asked;
        }
        if (today.isBefore(month.atDay(1))) {
            return null;
        }
        return today.isAfter(month.atEndOfMonth()) ? month.atEndOfMonth() : today;
    }

    static List<Resolve> selectors(ProgressRequest r, Instant now) {
        var cutoff = java.util.Objects.requireNonNullElse(r.knowledgeAt(), now);
        var choices = r.selectors();
        if (cutoff.isAfter(now)
                || choices == null
                || choices.isEmpty()
                || choices.size() > 2
                || choices.stream().anyMatch(java.util.Objects::isNull)
                || choices.stream().distinct().count() != choices.size()) {
            throw invalid();
        }
        List<Resolve> requests = new ArrayList<>();
        for (var choice : choices) {
            if (choice.type() == null) {
                throw invalid();
            }
            var at = choice.asOf();
            if ("AS_OF".equals(choice.type())) {
                if (at == null || at.isAfter(cutoff)) {
                    throw invalid();
                }
                requests.add(new Resolve(r.planId(), r.orgId(), "AS_OF", at));
            } else {
                if (at != null
                        || !("CURRENT".equals(choice.type()) || "ORIGINAL".equals(choice.type()))) {
                    throw invalid();
                }
                requests.add(
                        new Resolve(
                                r.planId(),
                                r.orgId(),
                                "CURRENT".equals(choice.type()) ? "AS_OF" : "ORIGINAL",
                                cutoff));
            }
        }
        return requests;
    }

    static Facts checked(Facts raw, GoalAssurance.Proof proof, @Nullable LocalDate day) {
        var watermark = proof.dataThrough();
        var status = raw.freshness();
        if (watermark != null && day != null && status != GoalProgress.Freshness.LATE) {
            status =
                    watermark.isBefore(day)
                            ? GoalProgress.Freshness.LATE
                            : GoalProgress.Freshness.READY;
        }
        return new Facts(raw.amount(), raw.complete(), status, raw.quality(), proof.control());
    }

    private static ProgressResult result(
            ProgressRequest request,
            List<BoundGoal> plans,
            @Nullable LocalDate day,
            @Nullable Facts facts,
            GoalAssurance.Proof proof,
            Instant observed) {
        var first = plans.getFirst();
        var primary = first.value();
        var q = facts == null ? null : facts.quality();
        var evidence =
                new ProgressEvidence(
                        primary.caliberId(),
                        first.orgRev(),
                        q == null ? QueryQuality.Outcome.UNKNOWN : q.outcome(),
                        q == null ? QueryQuality.Coverage.UNKNOWN : q.coverage(),
                        proof.control());
        List<ProgressRow> rows = new ArrayList<>();
        for (var bound : plans) {
            var plan = bound.value();
            var r =
                    day == null
                            ? GoalProgress.notStarted(plan.target())
                            : GoalProgress.calculate(
                                    YearMonth.parse(plan.month()),
                                    day,
                                    plan.target(),
                                    plan.curve().get(day),
                                    java.util.Objects.requireNonNull(facts));
            rows.add(
                    new ProgressRow(
                            request.selectors().get(rows.size()).type(),
                            plan.revision(),
                            plan.effectiveAt(),
                            r.state(),
                            r.riskCodes(),
                            r.automaticAllowed(),
                            r.actual(),
                            r.target(),
                            r.variance(),
                            r.remaining(),
                            r.excess(),
                            r.attainment(),
                            r.plannedToDate(),
                            r.paceVariance(),
                            r.pace()));
        }
        return new ProgressResult(
                primary.planId(),
                primary.orgId(),
                primary.currency(),
                primary.unit(),
                day,
                proof.dataThrough(),
                observed,
                evidence,
                List.copyOf(rows));
    }

    private static BiException invalid() {
        return new BiException(ErrorCode.INVALID_REQUEST, "请指定有效的目标版本、知识时点和月内截止日");
    }
}
