package com.easyfinance.periods.application.service;

import com.easyfinance.shared.domain.ConflictException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * CICLOS-01 F2: once an account uses the uniform model (one start day for the whole history) the forward-only validity entry points (EF-07 PUT with an effective label)
 * and the COR-04B budget adaptation must not be reachable, or two models would coexist. The code and tables stay (rollback to validities, history); only the entry
 * points answer 409 {@code PERIOD_MODEL_UNIFORM}. The flag exists for the legacy integration tests and for a controlled rollback to the original model.
 */
@Component
public class PeriodModelGuard {

    private final boolean legacyEntrypoints;

    public PeriodModelGuard(@Value("${easyfinance.periods.legacy-entrypoints:false}") boolean legacyEntrypoints) {
        this.legacyEntrypoints = legacyEntrypoints;
    }

    public void requireLegacyEntrypoint() {
        if (!legacyEntrypoints) {
            throw new ConflictException("PERIOD_MODEL_UNIFORM",
                    "Cycles are uniform for the whole history: use PUT /period-config with {cycleStartDay, previewHash} (preview first). Forward-only validities and budget adaptation are closed.");
        }
    }
}
