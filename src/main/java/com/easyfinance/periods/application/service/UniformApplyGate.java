package com.easyfinance.periods.application.service;

import com.easyfinance.shared.domain.ConflictException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * CICLOS-01 preventive protection (R1): applying the uniform cycle (PUT /period-config with a previewHash) moves budgets and installment impacts, so it is closed
 * until it is deliberately enabled by configuration ({@code easyfinance.periods.uniform-apply-enabled}, env {@code EASYFINANCE_PERIODS_UNIFORM_APPLY_ENABLED}).
 * Disabled by default: the preview stays available (read-only) and reports {@code applyEnabled=false}; the operation answers 409 before taking any lock,
 * claiming the Idempotency-Key or writing anything.
 */
@Component
public class UniformApplyGate {

    private final boolean enabled;

    public UniformApplyGate(@Value("${easyfinance.periods.uniform-apply-enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    public void requireEnabled() {
        if (!enabled) {
            throw new ConflictException("PERIOD_UNIFORM_APPLY_DISABLED",
                    "Applying the uniform cycle is not enabled in this environment. The preview is available; enabling the operation requires an explicit configuration change.");
        }
    }
}
