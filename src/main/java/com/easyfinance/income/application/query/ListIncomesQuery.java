package com.easyfinance.income.application.query;

import com.easyfinance.income.domain.model.IncomeStatus;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.LocalDate;
import java.util.List;

public record ListIncomesQuery(
        Long accountId,
        Integer year,
        Integer month,
        LocalDate from,
        LocalDate to,
        List<Long> categoryIds,
        Long participantId,
        IncomeStatus status,
        String search,
        PageQuery pageQuery,
        String sort,
        PeriodType periodType,
        Integer cycleStartDay,
        IncomeBasis basis,
        LocalDate windowFrom,
        LocalDate windowTo
) {
    public ListIncomesQuery {
        if (month != null && year == null) {
            throw new BusinessRuleViolationException("INCOME_DATE_INVALID", "Income month requires a year.");
        }
        if (year != null && (year < 2000 || year > 2100)) {
            throw new BusinessRuleViolationException("INCOME_DATE_INVALID", "Income year is invalid.");
        }
        if (month != null && (month < 1 || month > 12)) {
            throw new BusinessRuleViolationException("INCOME_DATE_INVALID", "Income month is invalid.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessRuleViolationException("INCOME_DATE_INVALID", "Date range is invalid.");
        }
        basis = basis == null ? IncomeBasis.ASSIGNED : basis;
        search = normalizeSearch(search);
        categoryIds = normalizeIds(categoryIds);
    }

    public ListIncomesQuery(Long accountId, Integer year, Integer month, LocalDate from, LocalDate to, List<Long> categoryIds, Long participantId,
                            IncomeStatus status, String search, PageQuery pageQuery, String sort) {
        this(accountId, year, month, from, to, categoryIds, participantId, status, search, pageQuery, sort, null, null, null, null, null);
    }

    public ListIncomesQuery(Long accountId, Integer year, Integer month, LocalDate from, LocalDate to, List<Long> categoryIds, Long participantId,
                            IncomeStatus status, String search, PageQuery pageQuery, String sort, PeriodType periodType, Integer cycleStartDay) {
        this(accountId, year, month, from, to, categoryIds, participantId, status, search, pageQuery, sort, periodType, cycleStartDay, null, null, null);
    }

    /** The same query restricted to a resolved period range instead of (year, month). */
    public ListIncomesQuery withPeriodRange(LocalDate periodFrom, LocalDate periodTo) {
        return new ListIncomesQuery(accountId, null, null, periodFrom, periodTo, categoryIds, participantId, status, search, pageQuery, sort, null, null, basis, null, null);
    }

    /** ASSIGNED basis: keeps the (year, month) label and carries the date window the automatic incomes of that label fall in. */
    public ListIncomesQuery withPeriodWindow(LocalDate periodFrom, LocalDate periodTo) {
        return new ListIncomesQuery(accountId, year, month, from, to, categoryIds, participantId, status, search, pageQuery, sort, null, null, basis, periodFrom, periodTo);
    }

    private static String normalizeSearch(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static List<Long> normalizeIds(List<Long> values) {
        return values == null || values.isEmpty() ? null : values;
    }
}
