package com.easyfinance.liquidity.application.usecase;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts.CreateFinancialAccount;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.FinancialAccounts;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.UpdateFinancialAccount;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.FinancialAccountView;
import com.easyfinance.liquidity.application.service.BalanceService;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/** CRUD of financial accounts (ADMIN writes, members read). Inactivation is refused while the account holds a balance or is in use (R12). */
@Service
public class FinancialAccountUseCase implements FinancialAccounts {

    private static final Set<String> STATUSES = Set.of("ACTIVE", "INACTIVE");

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort repository;
    private final BalanceService balances;

    public FinancialAccountUseCase(LiquidityContext ctx, LiquidityRepositoryPort repository, BalanceService balances) {
        this.ctx = ctx;
        this.repository = repository;
        this.balances = balances;
    }

    public static String normalize(String name) {
        return name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    static NotFoundException notFound() {
        return new NotFoundException("FINANCIAL_ACCOUNT_NOT_FOUND", "Financial account was not found.");
    }

    static FinancialAccountView view(FaRow r) {
        return new FinancialAccountView(r.id(), r.accountId(), r.name(), r.kind().name(), r.kind().accountClass(), r.ownerParticipantId(), r.status(), r.createdAt(), r.updatedAt());
    }

    @Override
    @Transactional
    public FinancialAccountView create(Long accountId, CreateFinancialAccount command) {
        ctx.admin(accountId);
        String name = requireName(command.name());
        if (command.kind() == null) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_KIND_REQUIRED", "kind is required.");
        }
        ctx.lockAccountShared(accountId);
        requireOwner(accountId, command.ownerParticipantId());
        if (repository.activeNameExists(accountId, normalize(name), null)) {
            throw new ConflictException("FINANCIAL_ACCOUNT_NAME_DUPLICATED", "An active financial account with that name already exists.");
        }
        FaRow row = repository.insertFinancialAccount(accountId, name, normalize(name), command.kind(), command.ownerParticipantId(), ctx.user().userId());
        ctx.audit("FINANCIAL_ACCOUNT_CREATED", "FINANCIAL_ACCOUNT", row.id(), accountId, map("kind", row.kind().name()), null, snapshot(row));
        return view(row);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FinancialAccountView> list(Long accountId, String status, FinancialAccountKind kind) {
        ctx.reader(accountId);
        if (status != null && !STATUSES.contains(status)) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_STATUS_INVALID", "status must be ACTIVE or INACTIVE.");
        }
        return repository.listFinancialAccounts(accountId, status, kind).stream().map(FinancialAccountUseCase::view).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public FinancialAccountView get(Long accountId, Long id) {
        ctx.reader(accountId);
        return view(repository.findFinancialAccount(accountId, id).orElseThrow(FinancialAccountUseCase::notFound));
    }

    @Override
    @Transactional
    public FinancialAccountView update(Long accountId, Long id, UpdateFinancialAccount command) {
        ctx.admin(accountId);
        ctx.lockAccountShared(accountId);
        repository.lockFinancialAccounts(accountId, List.of(id));
        FaRow current = repository.findFinancialAccount(accountId, id).orElseThrow(FinancialAccountUseCase::notFound);
        String name = command.name() == null ? current.name() : requireName(command.name());
        Long owner = current.ownerParticipantId();
        if (Boolean.TRUE.equals(command.clearOwner())) {
            if (command.ownerParticipantId() != null) {
                throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_OWNER_INVALID", "ownerParticipantId and clearOwner are mutually exclusive.");
            }
            owner = null;
        } else if (command.ownerParticipantId() != null) {
            requireOwner(accountId, command.ownerParticipantId());
            owner = command.ownerParticipantId();
        }
        String status = command.status() == null ? current.status() : command.status();
        if (!STATUSES.contains(status)) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_STATUS_INVALID", "status must be ACTIVE or INACTIVE.");
        }
        boolean inactivating = current.status().equals("ACTIVE") && status.equals("INACTIVE");
        boolean activating = current.status().equals("INACTIVE") && status.equals("ACTIVE");
        boolean sameName = normalize(name).equals(normalize(current.name())) && name.equals(current.name());
        boolean noChange = sameName && java.util.Objects.equals(owner, current.ownerParticipantId()) && status.equals(current.status());
        if (noChange) {
            return view(current);
        }
        if ((activating || !normalize(name).equals(normalize(current.name()))) && "ACTIVE".equals(status) && repository.activeNameExists(accountId, normalize(name), id)) {
            throw new ConflictException("FINANCIAL_ACCOUNT_NAME_DUPLICATED", "An active financial account with that name already exists.");
        }
        if (inactivating) {
            requireInactivable(accountId, current);
        }
        FaRow updated = repository.updateFinancialAccount(accountId, id, name, normalize(name), owner, status, ctx.user().userId());
        String type = inactivating ? "FINANCIAL_ACCOUNT_INACTIVATED" : activating ? "FINANCIAL_ACCOUNT_REACTIVATED" : "FINANCIAL_ACCOUNT_UPDATED";
        ctx.audit(type, "FINANCIAL_ACCOUNT", id, accountId, map("kind", updated.kind().name()), snapshot(current), snapshot(updated));
        return view(updated);
    }

    private void requireInactivable(Long accountId, FaRow fa) {
        OpeningRow opening = repository.activeOpening(accountId, fa.id()).orElse(null);
        if (opening != null) {
            LocalDate today = ctx.today();
            var computation = balances.compute(accountId, fa, opening, today.isBefore(opening.balanceDate()) ? opening.balanceDate() : today);
            if (computation.computed().signum() != 0) {
                throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_HAS_BALANCE", "The financial account has a balance of " + computation.computed().toPlainString() + "; bring it to zero before inactivating it.");
            }
        }
        if (repository.countOpenLinks(accountId, fa.id()) > 0 || repository.countOpenReconciliations(accountId, fa.id()) > 0) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_IN_USE", "The financial account has active payment methods linked or open reconciliation differences.");
        }
    }

    private void requireOwner(Long accountId, Long ownerParticipantId) {
        if (ownerParticipantId != null && !repository.isActiveMember(accountId, ownerParticipantId)) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_OWNER_INVALID", "The owner must be an active participant of the account.");
        }
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 120) {
            throw new BusinessRuleViolationException("FINANCIAL_ACCOUNT_NAME_INVALID", "name is required (max 120 characters).");
        }
        return name.trim().replaceAll("\\s+", " ");
    }

    private static java.util.Map<String, Object> snapshot(FaRow r) {
        return map("name", r.name(), "kind", r.kind().name(), "ownerParticipantId", r.ownerParticipantId(), "status", r.status());
    }
}
