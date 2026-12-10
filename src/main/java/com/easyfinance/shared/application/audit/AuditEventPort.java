package com.easyfinance.shared.application.audit;

/**
 * Output port for functional audit. Implementations join the caller's transaction, so a failed write rolls back the
 * business operation that emitted the event.
 */
public interface AuditEventPort {

    void record(AuditEvent event);
}
