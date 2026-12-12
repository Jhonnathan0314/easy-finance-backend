package com.easyfinance.liquidity.application.service;

import com.easyfinance.income.application.port.out.IncomeDestinationPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/** An income may only be assigned to an ACTIVE liquid financial account, and only when dated AFTER that account's opening day (R10: history is never reinterpreted). */
@Component
public class IncomeDestinationValidator implements IncomeDestinationPort {

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort repository;

    public IncomeDestinationValidator(LiquidityContext ctx, LiquidityRepositoryPort repository) {
        this.ctx = ctx;
        this.repository = repository;
    }

    @Override
    public void validate(Long accountId, Long financialAccountId, LocalDate incomeDate, Long requiredOwnerParticipantId) {
        ctx.lockAccountShared(accountId);
        repository.lockFinancialAccountShared(accountId, financialAccountId);
        FaRow fa = repository.findFinancialAccount(accountId, financialAccountId)
                .orElseThrow(() -> new NotFoundException("INCOME_DESTINATION_NOT_FOUND", "The destination financial account was not found."));
        if (requiredOwnerParticipantId != null && !requiredOwnerParticipantId.equals(fa.ownerParticipantId())) {
            throw new com.easyfinance.shared.domain.ForbiddenOperationException("INCOME_DESTINATION_NOT_ALLOWED", "A member can only receive incomes in financial accounts it owns.");
        }
        if (!fa.kind().isLiquid()) {
            throw new BusinessRuleViolationException("INCOME_DESTINATION_NOT_LIQUID", "An income can only be received in a cash, bank or wallet account.");
        }
        if (!"ACTIVE".equals(fa.status())) {
            throw new BusinessRuleViolationException("INCOME_DESTINATION_INACTIVE", "The destination financial account is inactive.");
        }
        OpeningRow opening = repository.activeOpening(accountId, financialAccountId).orElse(null);
        if (opening != null && !incomeDate.isAfter(opening.balanceDate())) {
            throw new BusinessRuleViolationException("INCOME_DESTINATION_BEFORE_OPENING",
                    "The income date must be after the opening balance date (" + opening.balanceDate() + ") of the destination account.");
        }
    }
}
