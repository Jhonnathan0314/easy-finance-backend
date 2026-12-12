package com.easyfinance.liquidity.application.usecase;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts.OpeningBalances;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.SetOpeningBalance;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.OpeningBalanceView;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.liquidity.domain.ReconciliationRules;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Opening balance (R9/R10): the balance at the CLOSE of balanceDate; only movements dated after it are computable. Immutable: setting a new one cancels the previous one
 * (both audited). Idempotent by idempotencyKey (replay 200 without writing, different body 409). Serialized with transfers through the financial account row lock.
 */
@Service
public class OpeningBalanceUseCase implements OpeningBalances {

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort repository;

    public OpeningBalanceUseCase(LiquidityContext ctx, LiquidityRepositoryPort repository) {
        this.ctx = ctx;
        this.repository = repository;
    }

    @Override
    @Transactional
    public OpeningBalanceView set(Long accountId, Long financialAccountId, SetOpeningBalance command) {
        var user = ctx.user();
        ctx.admin(accountId);
        String key = LiquidityContext.requireKey(command.idempotencyKey());
        if (command.balanceDate() == null) {
            throw new BusinessRuleViolationException("OPENING_BALANCE_DATE_REQUIRED", "balanceDate is required.");
        }
        BigDecimal amount = LiquidityContext.scale2(command.amount(), "OPENING_BALANCE_AMOUNT_INVALID", "amount is required with at most 2 decimals.");
        String note = command.note() == null || command.note().isBlank() ? null : command.note().trim();
        String hash = ReconciliationRules.sha256("opening|" + financialAccountId + '|' + command.balanceDate() + '|' + amount.toPlainString() + '|' + (note == null ? "" : note));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "OPENING", key);
        repository.lockFinancialAccounts(accountId, List.of(financialAccountId));
        OpeningRow existingByKey = repository.openingByKey(accountId, key).orElse(null);
        if (existingByKey != null) {
            if (!existingByKey.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(existingByKey, true, false);
        }
        FaRow fa = repository.findFinancialAccount(accountId, financialAccountId).orElseThrow(FinancialAccountUseCase::notFound);
        if (!"ACTIVE".equals(fa.status())) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_INACTIVE", "The financial account is inactive.");
        }
        if (command.balanceDate().isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("OPENING_BALANCE_DATE_IN_FUTURE", "The opening balance date cannot be after today (" + ctx.today() + ").");
        }
        if (fa.kind() == FinancialAccountKind.CREDIT_CARD && amount.signum() < 0) {
            throw new BusinessRuleViolationException("OPENING_BALANCE_AMOUNT_INVALID", "The opening debt of a credit card cannot be negative.");
        }
        OpeningRow previous = repository.activeOpening(accountId, financialAccountId).orElse(null);
        if (previous != null && command.balanceDate().isAfter(previous.balanceDate())
                && repository.countActiveTransfersBetween(accountId, financialAccountId, previous.balanceDate(), command.balanceDate()) > 0) {
            throw new BusinessRuleViolationException("OPENING_BALANCE_COVERS_TRANSFERS", "Active transfers of this account fall on or before the new balanceDate; cancel them first.");
        }
        if (previous != null) {
            repository.cancelOpening(accountId, previous.id(), user.userId());
        }
        OpeningRow created = repository.insertOpening(accountId, financialAccountId, command.balanceDate(), amount, note, key, hash, user.userId());
        ctx.audit(previous == null ? "OPENING_BALANCE_SET" : "OPENING_BALANCE_REPLACED", "FINANCIAL_ACCOUNT", financialAccountId, accountId,
                map("openingBalanceId", created.id(), "kind", fa.kind().name()),
                previous == null ? null : map("openingBalanceId", previous.id(), "balanceDate", previous.balanceDate(), "amount", previous.amount()),
                map("openingBalanceId", created.id(), "balanceDate", created.balanceDate(), "amount", created.amount()));
        return view(created, false, previous != null);
    }

    private static OpeningBalanceView view(OpeningRow r, boolean replayed, boolean replaced) {
        return new OpeningBalanceView(r.id(), r.financialAccountId(), r.balanceDate(), r.amount(), r.note(), r.status(), r.createdAt(), replayed, replaced);
    }
}
