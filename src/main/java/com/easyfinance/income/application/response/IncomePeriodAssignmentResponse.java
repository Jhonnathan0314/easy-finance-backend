package com.easyfinance.income.application.response;

import java.math.BigDecimal;
import java.util.List;

/** Result of a bulk period assignment: how many incomes were touched and where their amounts end up (effective period). */
public record IncomePeriodAssignmentResponse(int updated, BigDecimal totalAmount, List<ByPeriod> byPeriod) {

    public record ByPeriod(int year, int month, int count, BigDecimal totalAmount) {
    }
}
