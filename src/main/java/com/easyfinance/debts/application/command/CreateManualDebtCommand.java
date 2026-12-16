package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.DebtInterestPeriod;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.shared.domain.Money;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * For INTEREST_ONLY debts {@code startDate} is the operational date the history starts in the system (not the
 * disbursement date; the initial principal carries its own date and precision).
 */
public record CreateManualDebtCommand(
        Long accountId,
        Long participantId,
        String name,
        String description,
        Money totalAmount,
        Integer installmentCount,
        Money installmentAmount,
        LocalDate startDate,
        LocalDate dueDate,
        String notes,
        Money initialRemainingBalance,
        DebtRepaymentMode repaymentMode,
        BigDecimal periodicInterestRate,
        DebtInterestPeriod interestPeriod,
        LocalDate originatedOn,
        LocalDate initialPrincipalDate,
        CapitalMovementDatePrecision initialPrincipalDatePrecision,
        boolean includeInBudget,
        Long budgetCategoryId
) {
    public CreateManualDebtCommand(
            Long accountId, Long participantId, String name, String description, Money totalAmount,
            Integer installmentCount, Money installmentAmount, LocalDate startDate, LocalDate dueDate,
            String notes, Money initialRemainingBalance, DebtRepaymentMode repaymentMode,
            BigDecimal periodicInterestRate, DebtInterestPeriod interestPeriod, LocalDate originatedOn,
            LocalDate initialPrincipalDate, CapitalMovementDatePrecision initialPrincipalDatePrecision
    ) {
        this(accountId, participantId, name, description, totalAmount, installmentCount, installmentAmount, startDate,
                dueDate, notes, initialRemainingBalance, repaymentMode, periodicInterestRate, interestPeriod,
                originatedOn, initialPrincipalDate, initialPrincipalDatePrecision, false, null);
    }

    public CreateManualDebtCommand(
            Long accountId,
            Long participantId,
            String name,
            String description,
            Money totalAmount,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate dueDate,
            String notes,
            Money initialRemainingBalance
    ) {
        this(accountId, participantId, name, description, totalAmount, installmentCount, installmentAmount, startDate, dueDate, notes,
                initialRemainingBalance, DebtRepaymentMode.STANDARD, null, null, null, null, null, false, null);
    }

    public CreateManualDebtCommand(
            Long accountId,
            Long participantId,
            String name,
            String description,
            Money totalAmount,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate dueDate,
            String notes
    ) {
        this(accountId, participantId, name, description, totalAmount, installmentCount, installmentAmount, startDate, dueDate, notes, null);
    }
}
