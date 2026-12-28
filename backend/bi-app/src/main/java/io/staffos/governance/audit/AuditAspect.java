package io.staffos.governance.audit;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.governance.security.CurrentScope;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Writes an audit record for every {@link Audited} call, successful or not. */
@Aspect
@Component
public class AuditAspect {
    private static final Logger LOG = LoggerFactory.getLogger(AuditAspect.class);
    private final AuditSink sink;
    private final Clock clock;
    private final ThreadPoolExecutor writer =
            new ThreadPoolExecutor(
                    1,
                    2,
                    30,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(1024),
                    Thread.ofPlatform().daemon().name("bi-audit-", 0).factory(),
                    new ThreadPoolExecutor.CallerRunsPolicy());

    public AuditAspect(AuditSink sink, Clock clock) {
        this.sink = sink;
        this.clock = clock;
    }

    @PreDestroy
    void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                writer.shutdownNow();
            }
        } catch (InterruptedException ex) {
            writer.shutdownNow();
            Thread.currentThread().interrupt();
        }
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
            var record =
                    new AuditRecord(
                            clock.instant(),
                            scope == null ? "-" : scope.tenant(),
                            scope == null ? "anonymous" : scope.userId(),
                            audited.value(),
                            target,
                            outcome,
                            (System.nanoTime() - start) / 1_000_000);
            if (audited.async() && !writer.isShutdown()) {
                writer.execute(() -> {
                    try {
                        sink.record(record);
                    } catch (RuntimeException ex) {
                        LOG.warn(
                                "Async audit write failed for {}: {}",
                                audited.value(),
                                ex.getMessage());
                    }
                });
            } else {
                sink.record(record);
            }
        }
    }
}
