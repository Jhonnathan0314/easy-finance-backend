package com.easyfinance.debts.entrypoint.rest.mapper;

import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.response.DebtCapitalMovementResponse;
import com.easyfinance.debts.application.response.InterestProjectionResponse;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.debts.domain.model.DebtInterestPeriod;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.debts.entrypoint.rest.dto.DebtCapitalDto;
import com.easyfinance.debts.entrypoint.rest.dto.DebtCapitalMovementDto;
import com.easyfinance.debts.entrypoint.rest.dto.DebtInterestDto;
import com.easyfinance.debts.entrypoint.rest.dto.InterestProjectionResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.RegisterCapitalMovementRequest;
import com.easyfinance.debts.entrypoint.rest.dto.RegisterCapitalMovementResponseDto;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.PageResponse;
import com.easyfinance.debts.entrypoint.rest.dto.CreateManualDebtRequest;
import com.easyfinance.debts.entrypoint.rest.dto.DebtResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.PageResponseDto;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.CurrencyCode;
import com.easyfinance.shared.domain.Money;

import java.math.BigDecimal;
import java.util.function.Function;

public final class DebtRestMapper {

    private DebtRestMapper() {
    }

    public static CreateManualDebtCommand toCommand(Long accountId, CreateManualDebtRequest request) {
        return new CreateManualDebtCommand(
                accountId,
                request.participantId(),
                request.name(),
                request.description(),
                toPositiveCop(request.totalAmount(), "DEBT_AMOUNT_INVALID"),
                request.installmentCount(),
                request.installmentAmount() == null ? null : toPositiveCop(request.installmentAmount(), "DEBT_INSTALLMENT_AMOUNT_INVALID"),
                request.startDate(),
                request.dueDate(),
                request.notes(),
                null,
                parse(DebtRepaymentMode.class, request.repaymentMode(), "DEBT_REPAYMENT_MODE_INVALID", DebtRepaymentMode.STANDARD),
                request.periodicInterestRate(),
                parse(DebtInterestPeriod.class, request.interestPeriod(), "DEBT_INTEREST_PERIOD_INVALID", null),
                request.originatedOn(),
                request.initialPrincipalDate(),
                parse(CapitalMovementDatePrecision.class, request.initialPrincipalDatePrecision(), "CAPITAL_MOVEMENT_DATE_PRECISION_INVALID", CapitalMovementDatePrecision.UNKNOWN),
                Boolean.TRUE.equals(request.includeInBudget()),
                request.budgetCategoryId()
        );
    }

    public static RegisterCapitalMovementCommand toCommand(Long accountId, Long debtId, RegisterCapitalMovementRequest request) {
        return new RegisterCapitalMovementCommand(
                accountId,
                debtId,
                parse(CapitalMovementType.class, request.movementType(), "CAPITAL_MOVEMENT_TYPE_INVALID", null),
                toPositiveCop(request.amount(), "CAPITAL_MOVEMENT_AMOUNT_INVALID"),
                request.movementDate(),
                parse(CapitalMovementDatePrecision.class, request.datePrecision(), "CAPITAL_MOVEMENT_DATE_PRECISION_INVALID", CapitalMovementDatePrecision.UNKNOWN),
                parse(CapitalMovementCashEffect.class, request.cashEffect(), "CAPITAL_MOVEMENT_CASH_EFFECT_INVALID", CapitalMovementCashEffect.NONE),
                request.notes(),
                request.idempotencyKey() == null ? null : request.idempotencyKey().trim(),
                new com.easyfinance.debts.domain.model.CapitalMovementCash(request.paymentMethodId(), request.participantId(),
                        parse(com.easyfinance.debts.domain.model.CapitalMovementNoneReason.class, request.cashNoneReason(), "CAPITAL_MOVEMENT_CASH_NONE_REASON_INVALID", null),
                        request.cashReference() == null ? null : cashReferenceId(request.cashReference()))
        );
    }

    public static DebtCapitalMovementDto toDto(DebtCapitalMovementResponse r) {
        return new DebtCapitalMovementDto(r.id(), r.debtId(), r.movementType(), r.amount(), r.currency(), r.movementDate(),
                r.datePrecision(), r.cashEffect(), r.status(), r.notes(), r.createdAt(), r.idempotencyKey(),
                r.paymentMethodId(), r.participantId(), r.cashNoneReason(),
                r.cashReferenceIncomeId() == null ? null : new RegisterCapitalMovementRequest.CashReference("EF_INCOME", r.cashReferenceIncomeId()));
    }

    public static RegisterCapitalMovementResponseDto toDto(RegisterCapitalMovementResponse r) {
        return new RegisterCapitalMovementResponseDto(toDto(r.movement()), toDto(r.debt()), r.replayed());
    }

    public static InterestProjectionResponseDto toDto(InterestProjectionResponse r) {
        return new InterestProjectionResponseDto(r.currentBalance(), r.periodicInterestRate(), r.expectedInterest(),
                r.extraCapital(), r.balanceAfter(), r.expectedInterestAfter(), r.monthlySaving());
    }

    private static Long cashReferenceId(com.easyfinance.debts.entrypoint.rest.dto.RegisterCapitalMovementRequest.CashReference reference) {
        if (reference.kind() == null || !"EF_INCOME".equals(reference.kind().trim().toUpperCase(java.util.Locale.ROOT)) || reference.id() == null) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_REFERENCE_INVALID", "cashReference must be {kind: EF_INCOME, id}.");
        }
        return reference.id();
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String code, E defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessRuleViolationException(code, "Invalid value: " + value);
        }
    }

    public static DebtResponseDto toDto(DebtResponse response) {
        return new DebtResponseDto(
                response.id(),
                response.accountId(),
                response.participantId(),
                response.originExpenseId(),
                response.sourceType(),
                response.name(),
                response.description(),
                response.totalAmount(),
                response.scheduledTotalAmount(),
                response.totalCurrency(),
                response.remainingAmount(),
                response.remainingCurrency(),
                response.installmentCount(),
                response.installmentAmount(),
                response.installmentCurrency(),
                response.startDate(),
                response.endDate(),
                response.state(),
                response.notes(),
                response.createdAt(),
                response.updatedAt(),
                response.repaymentMode(),
                response.periodicInterestRate(),
                response.interestPeriod(),
                response.originatedOn(),
                response.includeInBudget(),
                response.budgetCategoryId(),
                response.interest() == null ? null : new DebtInterestDto(
                        response.interest().expectedInterestPerPeriod(),
                        response.interest().nominalAnnualRate(),
                        response.interest().effectiveAnnualRate(),
                        response.interest().interestPaidTotal(),
                        response.interest().interestPaymentsCount(),
                        response.interest().lastInterestPaymentDate()
                ),
                response.capital() == null ? null : new DebtCapitalDto(
                        response.capital().initialPrincipal(),
                        response.capital().additionalDisbursementsTotal(),
                        response.capital().totalDisbursed(),
                        response.capital().capitalAmortized(),
                        response.capital().pendingCapital(),
                        response.capital().consistent()
                )
        );
    }

    public static <T, R> PageResponseDto<R> toDto(PageResponse<T> response, Function<T, R> mapper) {
        return new PageResponseDto<>(
                response.content().stream().map(mapper).toList(),
                response.page(),
                response.size(),
                response.totalElements(),
                response.totalPages()
        );
    }

    private static Money toPositiveCop(BigDecimal amount, String code) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessRuleViolationException(code, "Amount must be greater than zero in COP.");
        }
        return Money.positive(amount, CurrencyCode.COP);
    }
}
