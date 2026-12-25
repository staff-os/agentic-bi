package io.staffos.governance.audit;

import java.time.Instant;

/**
 * One audited action.
 *
 * @param at when
 * @param tenant tenant
 * @param user user id
 * @param action e.g. {@code query.execute}
 * @param target what it acted on (session, plan, caliber ...)
 * @param outcome ok or the error code
 * @param millis duration
 */
public record AuditRecord(
        Instant at,
        String tenant,
        String user,
        String action,
        String target,
        String outcome,
        long millis) {}
