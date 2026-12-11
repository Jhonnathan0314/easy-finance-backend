package com.easyfinance.periods.application.service;

import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort.StoredConfig;
import com.easyfinance.periods.application.response.PeriodResponses.ConfigItem;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodView;
import com.easyfinance.periods.domain.ResolvedPeriod;

public final class PeriodViews {

    private PeriodViews() {
    }

    public static PeriodView view(ResolvedPeriod p) {
        return new PeriodView(p.label().getYear(), p.label().getMonthValue(), p.start(), p.end(), p.days(), p.type().name(), p.transition());
    }

    public static ConfigItem item(StoredConfig c) {
        return new ConfigItem(c.id(), c.cycleStartDay(), c.effectiveYear(), c.effectiveMonth(), c.createdAt());
    }
}
