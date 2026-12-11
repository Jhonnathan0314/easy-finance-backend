package com.easyfinance.periods.application.port.in;

import com.easyfinance.periods.application.command.PeriodCommands.ListPeriods;
import com.easyfinance.periods.application.command.PeriodCommands.ResolvePeriod;
import com.easyfinance.periods.application.command.PeriodCommands.SetPeriodConfig;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodConfigView;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodView;

import java.util.List;

public final class PeriodPorts {

    private PeriodPorts() {
    }

    public interface PeriodConfigPort {
        PeriodConfigView get(Long accountId);

        PeriodConfigView set(SetPeriodConfig command);
    }

    public interface PeriodQueryPort {
        PeriodView resolve(ResolvePeriod query);

        List<PeriodView> list(ListPeriods query);
    }
}
