package io.aibi.governance.audit;

/** Where audit records go (database table, log pipeline). */
@FunctionalInterface
public interface AuditSink {
  void record(AuditRecord record);
}
