package io.staffos.governance.audit;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.governance.security.CurrentScope;
import java.time.Clock;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

/** Writes an audit record for every {@link Audited} call, successful or not. */
@Aspect
@Component
public class AuditAspect {
    private final AuditSink sink;
    private final Clock clock;

    public AuditAspect(AuditSink sink, Clock clock) {
        this.sink = sink;
        this.clock = clock;
    }

    @Around("@annotation(audited)")
    public Object audit(ProceedingJoinPoint pjp, Audited audited) throws Throwable {
        long start = System.nanoTime();
        String target = "";
        for (Object arg : pjp.getArgs()) {
            if (arg instanceof java.util.UUID id) {
                target = id.toString();
                break;
            }
            if (arg instanceof String s) {
                target = s;
                break;
            }
        }
        String outcome = "ok";
        try {
            return pjp.proceed();
        } catch (BiException e) {
            outcome = e.code().name();
            throw e;
        } catch (RuntimeException e) {
            outcome = "INTERNAL";
            throw e;
        } finally {
            Scope scope;
            try {
                scope = CurrentScope.get();
            } catch (BiException e) {
                scope = null;
            }
            sink.record(
                    new AuditRecord(
                            clock.instant(),
                            scope == null ? "-" : scope.tenant(),
                            scope == null ? "anonymous" : scope.userId(),
                            audited.value(),
                            target,
                            outcome,
                            (System.nanoTime() - start) / 1_000_000));
        }
    }
}
