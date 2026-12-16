package com.easyfinance.budgets.entrypoint.rest.mapper;

import com.easyfinance.budgets.application.command.ApplySubBudgetForwardCommand;
import com.easyfinance.budgets.application.command.CreateSubBudgetCommand;
import com.easyfinance.budgets.application.command.CreateAnnualBudgetCommand;
import com.easyfinance.budgets.application.command.CreateAnnualSubBudgetBaseCommand;
import com.easyfinance.budgets.application.command.DuplicateBudgetCommand;
import com.easyfinance.budgets.application.command.PreviewSubBudgetForwardCommand;
import com.easyfinance.budgets.application.command.SubBudgetForwardAction;
import com.easyfinance.budgets.application.command.UpdateSubBudgetCommand;
import com.easyfinance.budgets.application.command.UpsertBudgetCommand;
import com.easyfinance.budgets.application.response.BudgetDetailResponse;
import com.easyfinance.budgets.application.response.BudgetImpactResponse;
import com.easyfinance.budgets.application.response.BudgetResponse;
import com.easyfinance.budgets.application.response.AnnualBudgetResponse;
import com.easyfinance.budgets.application.response.PageResponse;
import com.easyfinance.budgets.application.response.SubBudgetForwardApplyResponse;
import com.easyfinance.budgets.application.response.SubBudgetForwardMonthPlan;
import com.easyfinance.budgets.application.response.SubBudgetForwardMonthResult;
import com.easyfinance.budgets.application.response.SubBudgetForwardPlanResponse;
import com.easyfinance.budgets.application.response.SubBudgetResponse;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.budgets.entrypoint.rest.dto.BudgetDetailResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.BudgetImpactResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.BudgetResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.AnnualBudgetResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.CreateAnnualBudgetRequest;
import com.easyfinance.budgets.entrypoint.rest.dto.CreateAnnualSubBudgetBaseRequest;
import com.easyfinance.budgets.entrypoint.rest.dto.CreateSubBudgetRequest;
import com.easyfinance.budgets.entrypoint.rest.dto.DuplicateBudgetRequest;
import com.easyfinance.budgets.entrypoint.rest.dto.PageResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.SubBudgetForwardApplyRequest;
import com.easyfinance.budgets.entrypoint.rest.dto.SubBudgetForwardApplyResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.SubBudgetForwardMonthPlanDto;
import com.easyfinance.budgets.entrypoint.rest.dto.SubBudgetForwardMonthResultDto;
import com.easyfinance.budgets.entrypoint.rest.dto.SubBudgetForwardPlanResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.SubBudgetForwardRequest;
import com.easyfinance.budgets.entrypoint.rest.dto.SubBudgetResponseDto;
import com.easyfinance.budgets.entrypoint.rest.dto.UpdateSubBudgetRequest;
import com.easyfinance.budgets.entrypoint.rest.dto.UpsertBudgetRequest;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.Money;

import java.util.List;
import java.util.function.Function;

public final class BudgetRestMapper {

    private BudgetRestMapper() {
    }

    public static UpsertBudgetCommand toCommand(Long accountId, Integer year, Integer month, UpsertBudgetRequest request) {
        return toCommand(accountId, year, month, request, null);
    }

    public static UpsertBudgetCommand toCommand(Long accountId, Integer year, Integer month, UpsertBudgetRequest request, PeriodType periodType) {
        return new UpsertBudgetCommand(
                accountId,
                year,
                month,
                request == null ? null : request.name(),
                request == null || request.status() == null ? null : BudgetStatus.valueOf(request.status().name()),
                periodType
        );
    }

    public static CreateAnnualBudgetCommand toCommand(Long accountId, CreateAnnualBudgetRequest request) {
        return new CreateAnnualBudgetCommand(
                accountId,
                request.year(),
                request.name(),
                request.status() == null ? null : BudgetStatus.valueOf(request.status().name()),
                request.subBudgets() == null ? null : request.subBudgets().stream().map(BudgetRestMapper::toCommand).toList()
        );
    }

    private static CreateAnnualSubBudgetBaseCommand toCommand(CreateAnnualSubBudgetBaseRequest request) {
        return new CreateAnnualSubBudgetBaseCommand(
                request.name(),
                request.categoryId(),
                Money.cop(request.plannedAmount()),
                request.participantId()
        );
    }

    public static DuplicateBudgetCommand toCommand(Long accountId, Integer sourceYear, Integer sourceMonth, DuplicateBudgetRequest request) {
        return new DuplicateBudgetCommand(
                accountId,
                sourceYear,
                sourceMonth,
                request.targetYear(),
                request.targetMonth(),
                request.name()
        );
    }

    public static CreateSubBudgetCommand toCommand(Long accountId, Long budgetId, CreateSubBudgetRequest request) {
        return new CreateSubBudgetCommand(accountId, budgetId, request.categoryId(), request.participantId(), request.name(), Money.cop(request.plannedAmount()), request.categoryScope());
    }

    public static UpdateSubBudgetCommand toCommand(Long accountId, Long budgetId, Long subBudgetId, UpdateSubBudgetRequest request) {
        return new UpdateSubBudgetCommand(accountId, budgetId, subBudgetId, request.categoryId(), request.participantId(), request.name(), Money.cop(request.plannedAmount()), request.categoryScope());
    }

    public static PreviewSubBudgetForwardCommand toPreviewCommand(Long accountId, Long budgetId, SubBudgetForwardRequest request) {
        return new PreviewSubBudgetForwardCommand(
                accountId,
                budgetId,
                SubBudgetForwardAction.valueOf(request.action().name()),
                request.subBudgetId(),
                request.categoryId(),
                request.participantId(),
                request.name(),
                request.plannedAmount() == null ? null : Money.cop(request.plannedAmount())
        );
    }

    public static ApplySubBudgetForwardCommand toApplyCommand(Long accountId, Long budgetId, SubBudgetForwardApplyRequest request) {
        return new ApplySubBudgetForwardCommand(
                accountId,
                budgetId,
                SubBudgetForwardAction.valueOf(request.action().name()),
                request.subBudgetId(),
                request.categoryId(),
                request.participantId(),
                request.name(),
                request.plannedAmount() == null ? null : Money.cop(request.plannedAmount()),
                request.months() == null ? List.of() : request.months()
        );
    }

    public static BudgetResponseDto toDto(BudgetResponse response) {
        return new BudgetResponseDto(response.id(), response.accountId(), response.year(), response.month(), response.name(), response.status(),
                response.periodType(), response.periodStart(), response.periodEnd(), response.transition(), response.createdAt(), response.updatedAt());
    }

    public static AnnualBudgetResponseDto toDto(AnnualBudgetResponse response) {
        return new AnnualBudgetResponseDto(
                response.accountId(),
                response.year(),
                response.createdBudgets().stream().map(BudgetRestMapper::toDto).toList(),
                response.createdMonthCount(),
                response.reusedMonthCount(),
                response.preservedSubBudgetCount(),
                response.preservedSubBudgetDifferentAmountCount(),
                response.message()
        );
    }

    public static BudgetDetailResponseDto toDto(BudgetDetailResponse response) {
        return new BudgetDetailResponseDto(
                toDto(response.budget()),
                response.subBudgets().stream().map(BudgetRestMapper::toDto).toList(),
                response.impacts().stream().map(BudgetRestMapper::toDto).toList()
        );
    }

    public static SubBudgetResponseDto toDto(SubBudgetResponse response) {
        return new SubBudgetResponseDto(
                response.id(),
                response.accountId(),
                response.budgetId(),
                response.categoryId(),
                response.categoryScope(),
                response.participantId(),
                response.debtId(),
                response.name(),
                response.plannedAmount(),
                response.plannedCurrency(),
                response.spentAmount(),
                response.spentCurrency(),
                response.status(),
                response.sourceType(),
                response.createdAt(),
                response.updatedAt()
        );
    }

    public static BudgetImpactResponseDto toDto(BudgetImpactResponse response) {
        return new BudgetImpactResponseDto(
                response.id(),
                response.accountId(),
                response.budgetId(),
                response.subBudgetId(),
                response.debtId(),
                response.expenseId(),
                response.periodYear(),
                response.periodMonth(),
                response.expectedAmount(),
                response.expectedCurrency(),
                response.paidAmount(),
                response.paidCurrency(),
                response.status(),
                response.sourceType(),
                response.createdAt(),
                response.updatedAt()
        );
    }

    public static SubBudgetForwardPlanResponseDto toDto(SubBudgetForwardPlanResponse response) {
        return new SubBudgetForwardPlanResponseDto(response.months().stream().map(BudgetRestMapper::toDto).toList());
    }

    private static SubBudgetForwardMonthPlanDto toDto(SubBudgetForwardMonthPlan plan) {
        return new SubBudgetForwardMonthPlanDto(
                plan.year(),
                plan.month(),
                plan.budgetId(),
                plan.status().name(),
                plan.currentSubBudgetId(),
                plan.currentName(),
                plan.currentCategoryId(),
                plan.currentParticipantId(),
                plan.currentPlannedAmount(),
                plan.proposedName(),
                plan.proposedCategoryId(),
                plan.proposedParticipantId(),
                plan.proposedPlannedAmount()
        );
    }

    public static SubBudgetForwardApplyResponseDto toDto(SubBudgetForwardApplyResponse response) {
        return new SubBudgetForwardApplyResponseDto(response.months().stream().map(BudgetRestMapper::toDto).toList());
    }

    private static SubBudgetForwardMonthResultDto toDto(SubBudgetForwardMonthResult result) {
        return new SubBudgetForwardMonthResultDto(result.year(), result.month(), result.outcome(), result.reason());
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
}
