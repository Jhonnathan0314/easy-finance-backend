package com.easyfinance.periods.application.command;

import com.easyfinance.periods.domain.PeriodType;

import java.time.LocalDate;

public final class PeriodCommands {

    private PeriodCommands() {
    }

    public record SetPeriodConfig(Long accountId, Integer cycleStartDay, Integer effectiveYear, Integer effectiveMonth) {
    }

    public record ResolvePeriod(Long accountId, Integer year, Integer month, LocalDate date, PeriodType periodType, Integer cycleStartDay) {
    }

    public record ListPeriods(Long accountId, Integer count, PeriodType periodType, Integer cycleStartDay, Integer endYear, Integer endMonth) {
    }

    public record ApplyUniformCycle(Long accountId, Integer cycleStartDay, String previewHash) {
    }
}
