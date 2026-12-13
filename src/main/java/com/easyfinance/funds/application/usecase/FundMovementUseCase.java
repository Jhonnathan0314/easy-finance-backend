package com.easyfinance.funds.application.usecase;

import com.easyfinance.funds.application.port.out.FundRepositoryPort;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.ExpenseRef;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.FaRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.FundRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.MovementRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.TransferRef;
import com.easyfinance.funds.application.response.FundViews.FundMovementResult;
import com.easyfinance.funds.application.response.FundViews.FundMovementView;
import com.easyfinance.funds.application.service.FundAccess;
import com.easyfinance.funds.application.service.FundAccess.Actor;
import com.easyfinance.funds.application.service.FundAssembler;
import com.easyfinance.funds.application.service.FundAssembler.CycleMode;
import com.easyfinance.funds.domain.FundMath;
import com.easyfinance.funds.domain.FundMath.Flow;
import com.easyfinance.funds.domain.FundMath.Negative;
import com.easyfinance.funds.domain.FundRules;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.funds.domain.FundingMode;
import com.easyfinance.funds.domain.Hashes;
import com.easyfinance.funds.domain.MovementType;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException.Detail;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.infrastructure.cashreference.CashReferenceMath;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Fund movements (aportes, retiros, utilizaciones, saldo inicial declarado), cancellation and replacement. Invariants, all validated UNDER the fund row lock:
 * (1) the balance is never negative at ANY recorded date (the whole chronological sequence is re-evaluated, also when cancelling an inflow or replacing a movement);
 * (2) the accumulated amount of the utilizations that reference an expense never exceeds its effective amount, and of the TRANSFERRED contributions that reference a transfer never exceeds the transfer;
 * (3) a movement never creates an expense / income / transfer. Lock order: account FOR SHARE -> idempotency key -> fund FOR UPDATE -> held financial account FOR SHARE -> referenced transfer / expense FOR UPDATE.
 */
@Service
public class FundMovementUseCase {

    public record RegisterMovement(MovementType movementType, BigDecimal amount, LocalDate movementDate, FundingMode fundingMode, Long transferId, Long expenseId, Long participantId, String reason, String idempotencyKey, Long cardPaymentTransferId) {
    }

    private final LiquidityContext ctx;
    private final FundAccess access;
    private final FundRepositoryPort repository;
    private final FundAssembler assembler;

    public FundMovementUseCase(LiquidityContext ctx, FundAccess access, FundRepositoryPort repository, FundAssembler assembler) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
    }

    // ------------------------------------------------------------------------------------------------ register
    @Transactional
    public FundMovementResult register(Long accountId, Long fundId, RegisterMovement c) {
        return write(accountId, fundId, null, c);
    }

    @Transactional
    public FundMovementResult replace(Long accountId, Long fundId, Long movementId, RegisterMovement c) {
        return write(accountId, fundId, movementId, c);
    }

    private FundMovementResult write(Long accountId, Long fundId, Long replacedId, RegisterMovement c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        if (c.movementType() == null || c.movementDate() == null) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_FIELDS_REQUIRED", "movementType and movementDate are required.");
        }
        BigDecimal amount = LiquidityContext.scale2(c.amount(), "FUND_MOVEMENT_AMOUNT_INVALID", "amount must be greater than zero with at most 2 decimals.");
        if (amount.signum() <= 0 || amount.compareTo(new BigDecimal("999999999999999")) > 0) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_AMOUNT_INVALID", "amount must be greater than zero.");
        }
        if (c.reason() != null && c.reason().length() > 500) {
            throw new BusinessRuleViolationException("FUND_REASON_INVALID", "reason cannot exceed 500 characters.");
        }
        FundingMode mode = c.fundingMode() == null ? FundingMode.VIRTUAL : c.fundingMode();
        String reason = c.reason() == null || c.reason().isBlank() ? null : c.reason().trim();
        String hash = Hashes.sha256("fundmove|" + fundId + '|' + replacedId + '|' + c.movementType() + '|' + amount.toPlainString() + '|' + c.movementDate() + '|' + mode + '|' + c.transferId() + '|' + c.expenseId() + '|'
                + c.participantId() + '|' + (reason == null ? "" : reason) + (c.cardPaymentTransferId() == null ? "" : "|card:" + c.cardPaymentTransferId()));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "FUND_MOVEMENT:" + fundId, key);
        FundRow fund = access.visibleLocked(accountId, fundId, actor);
        MovementRow existing = repository.movementByKey(accountId, fundId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return result(accountId, fund, existing, actor, true);
        }
        MovementRow replaced = null;
        if (replacedId != null) {
            replaced = repository.findMovement(accountId, fundId, replacedId).orElseThrow(() -> new NotFoundException("FUND_MOVEMENT_NOT_FOUND", "Fund movement was not found."));
            if (!"ACTIVE".equals(replaced.status())) {
                throw new ConflictException("FUND_MOVEMENT_NOT_ACTIVE", "Only an ACTIVE movement can be replaced.");
            }
        }
        // permissions (R10)
        if (!FundRules.canMove(actor.admin(), actor.participantId(), fund.scope(), fund.ownerParticipantId(), c.movementType())
                || (replaced != null && !FundRules.canMove(actor.admin(), actor.participantId(), fund.scope(), fund.ownerParticipantId(), replaced.type()))) {
            throw new ForbiddenOperationException(FundAccess.OPERATION_NOT_ALLOWED, "You are not allowed to register this movement in this fund.");
        }
        if (replaced != null && !actor.admin() && replaced.participantId() != actor.participantId()) {
            throw new ForbiddenOperationException(FundAccess.OPERATION_NOT_ALLOWED, "A member can only replace movements registered for itself.");
        }
        long participant = c.participantId() == null ? actor.participantId() : c.participantId();
        if (!actor.admin() && participant != actor.participantId()) {
            throw new ForbiddenOperationException(FundAccess.OPERATION_NOT_ALLOWED, "A member can only register movements for itself.");
        }
        if (actor.admin() && participant != actor.participantId() && !repository.isActiveMember(accountId, participant)) {
            throw new BusinessRuleViolationException("FUND_PARTICIPANT_INVALID", "participantId must be an active participant of the account.");
        }
        if (fund.state() != FundState.ACTIVE) {
            throw new BusinessRuleViolationException("FUND_NOT_ACTIVE", "The fund is " + fund.state() + ": reopen or renew it to register movements.");
        }
        if (c.movementDate().isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_DATE_INVALID", "The movement date cannot be after today (" + ctx.today() + ").");
        }
        // shape
        if (mode == FundingMode.TRANSFERRED && c.movementType() != MovementType.CONTRIBUTION) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_INVALID", "Only a CONTRIBUTION can be TRANSFERRED.");
        }
        if (mode == FundingMode.VIRTUAL && c.transferId() != null) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_INVALID", "transferId is only valid for TRANSFERRED contributions.");
        }
        if (c.expenseId() != null && c.movementType() != MovementType.UTILIZATION) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_INVALID", "expenseId is only valid for UTILIZATION.");
        }
        if (c.cardPaymentTransferId() != null && c.movementType() != MovementType.WITHDRAWAL) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_INVALID", "cardPaymentTransferId is only valid for WITHDRAWAL.");
        }
        if (c.movementType() == MovementType.OPENING_BALANCE) {
            MovementRow opening = repository.activeOpening(accountId, fundId).orElse(null);
            if (opening != null && (replaced == null || opening.id() != replaced.id())) {
                throw new BusinessRuleViolationException("FUND_OPENING_EXISTS", "The fund already has a declared opening balance: cancel or replace it.");
            }
        }
        // dedicated account: a MEMBER must own the account for ANY movement; TRANSFERRED requires it and references the transfer
        if (fund.heldFinancialAccountId() != null) {
            repository.lockFinancialAccountShared(accountId, fund.heldFinancialAccountId());
            FaRow held = repository.findFinancialAccount(accountId, fund.heldFinancialAccountId()).orElse(null);
            if (!actor.admin() && (held == null || !java.util.Objects.equals(held.ownerParticipantId(), actor.participantId()))) {
                throw new ForbiddenOperationException(FundAccess.FINANCIAL_ACCOUNT_NOT_ALLOWED, "A member can only move a fund held in a financial account it owns.");
            }
        }
        Long excluded = replaced == null ? null : replaced.id();
        if (mode == FundingMode.TRANSFERRED) {
            requireTransferCapacity(accountId, fund, c.transferId(), amount, excluded);
        }
        if (c.expenseId() != null) {
            requireExpenseCapacity(accountId, c.expenseId(), amount, excluded);
        }
        if (c.cardPaymentTransferId() != null) {
            requireCardPaymentCapacity(accountId, fund, c.cardPaymentTransferId(), amount, excluded);
        }
        // the balance never negative over the whole chronological sequence (new flow = -1 id)
        Set<Long> remove = replaced == null ? Set.of() : Set.of(replaced.id());
        requireNonNegative(accountId, fund, remove, List.of(new Flow(-1, c.movementDate(), FundMath.signed(c.movementType(), amount))));

        if (replaced != null) {
            repository.cancelMovement(accountId, replaced.id(), "Replaced" + (reason == null ? "" : ": " + reason), actor.userId());
        }
        MovementRow created = repository.insertMovement(accountId, fundId, c.movementType(), amount, c.movementDate(), mode, mode == FundingMode.TRANSFERRED ? c.transferId() : null, c.expenseId(), participant, reason,
                replacedId, key, hash, actor.userId(), c.cardPaymentTransferId());
        if (replaced != null) {
            ctx.audit("FUND_MOVEMENT_REPLACED", "FUND_MOVEMENT", created.id(), accountId, map("fundId", fundId, "replacedMovementId", replaced.id()), movementState(replaced), movementState(created));
        } else {
            ctx.audit("FUND_MOVEMENT_CREATED", "FUND_MOVEMENT", created.id(), accountId, map("fundId", fundId, "movementType", created.type().name(), "fundingMode", created.mode().name()), null, movementState(created));
        }
        return result(accountId, fund, created, actor, false);
    }

    /** Locked, accumulated: the transfer must be an ACTIVE transfer INTO the held account and the contributions that reference it must fit in its amount. */
    private void requireTransferCapacity(Long accountId, FundRow fund, Long transferId, BigDecimal adding, Long excludeMovementId) {
        if (fund.heldFinancialAccountId() == null) {
            throw new BusinessRuleViolationException("FUND_HELD_ACCOUNT_REQUIRED", "A TRANSFERRED contribution requires a fund held in a financial account.");
        }
        if (transferId == null) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_INVALID", "transferId is required for a TRANSFERRED contribution.");
        }
        TransferRef transfer = repository.findTransfer(accountId, transferId, true).filter(t -> "ACTIVE".equals(t.status()))
                .orElseThrow(() -> new BusinessRuleViolationException("FUND_REFERENCE_RECORD_UNAVAILABLE", "The referenced transfer does not exist in this account or is not active."));
        if ("LIABILITY_PAYMENT".equals(transfer.kind())) {
            throw new BusinessRuleViolationException("FUND_REFERENCE_RECORD_UNAVAILABLE", "A contribution can only reference an ASSET_TRANSFER, not a card payment.");
        }
        if (transfer.toId() != fund.heldFinancialAccountId()) {
            throw new BusinessRuleViolationException("FUND_TRANSFER_DESTINATION_MISMATCH", "The destination of the transfer must be the financial account that holds the fund.");
        }
        BigDecimal referenced = repository.transferReferenced(accountId, transferId, excludeMovementId);
        if (!CashReferenceMath.fits(transfer.amount(), referenced, adding)) {
            throw new BusinessRuleViolationException("FUND_REFERENCE_EXCEEDS_RECORD", "The transfer has an amount of " + transfer.amount().toPlainString() + ", of which " + referenced.toPlainString()
                    + " is already referenced by other active contributions; this movement adds " + adding.toPlainString() + ".");
        }
    }

    /**
     * EF-11 (additive): a WITHDRAWAL can state that it funds the payment of the credit card the fund is linked to. The referenced transfer must be an ACTIVE LIABILITY_PAYMENT into that card and the accumulated
     * withdrawals that reference it never exceed its amount. Disjoint from the TRANSFERRED contributions, which only reference ASSET_TRANSFERs. Locks the transfer row FOR UPDATE.
     */
    private void requireCardPaymentCapacity(Long accountId, FundRow fund, Long transferId, BigDecimal adding, Long excludeMovementId) {
        if (fund.cardFinancialAccountId() == null) {
            throw new BusinessRuleViolationException("FUND_CARD_ACCOUNT_REQUIRED", "The fund is not linked to a credit card (cardFinancialAccountId): a withdrawal cannot reference a card payment.");
        }
        repository.lockFinancialAccountShared(accountId, fund.cardFinancialAccountId());
        TransferRef transfer = repository.findTransfer(accountId, transferId, true).filter(t -> "ACTIVE".equals(t.status()))
                .orElseThrow(() -> new BusinessRuleViolationException("FUND_REFERENCE_RECORD_UNAVAILABLE", "The referenced transfer does not exist in this account or is not active."));
        if (!"LIABILITY_PAYMENT".equals(transfer.kind())) {
            throw new BusinessRuleViolationException("FUND_REFERENCE_RECORD_UNAVAILABLE", "The referenced transfer must be a LIABILITY_PAYMENT (a payment of the card).");
        }
        if (transfer.toId() != fund.cardFinancialAccountId()) {
            throw new BusinessRuleViolationException("FUND_TRANSFER_DESTINATION_MISMATCH", "The destination of the payment must be the credit card the fund is linked to.");
        }
        BigDecimal referenced = repository.cardPaymentReferenced(accountId, transferId, excludeMovementId);
        if (!CashReferenceMath.fits(transfer.amount(), referenced, adding)) {
            throw new BusinessRuleViolationException("FUND_REFERENCE_EXCEEDS_RECORD", "The card payment has an amount of " + transfer.amount().toPlainString() + ", of which " + referenced.toPlainString()
                    + " is already referenced by other active withdrawals; this movement adds " + adding.toPlainString() + ".");
        }
    }

    private void requireExpenseCapacity(Long accountId, Long expenseId, BigDecimal adding, Long excludeMovementId) {
        ExpenseRef expense = repository.findExpense(accountId, expenseId, true).filter(ExpenseRef::active)
                .orElseThrow(() -> new BusinessRuleViolationException("FUND_REFERENCE_RECORD_UNAVAILABLE", "The referenced expense does not exist in this account or is not an active simple expense."));
        BigDecimal referenced = repository.expenseUtilized(accountId, expenseId, excludeMovementId);
        if (!CashReferenceMath.fits(expense.effective(), referenced, adding)) {
            throw new BusinessRuleViolationException("FUND_REFERENCE_EXCEEDS_RECORD", "The expense has an effective amount of " + expense.effective().toPlainString() + ", of which " + referenced.toPlainString()
                    + " is already covered by other active utilizations; this movement adds " + adding.toPlainString() + ".");
        }
    }

    private void requireNonNegative(Long accountId, FundRow fund, Set<Long> remove, List<Flow> add) {
        List<Flow> flows = FundMath.with(repository.activeFlows(accountId, fund.id()), remove, add);
        FundMath.firstNegative(flows).ifPresent(n -> {
            throw insufficient(n, FundMath.balance(flows));
        });
    }

    static DetailedBusinessRuleViolationException insufficient(Negative n, BigDecimal finalBalance) {
        return new DetailedBusinessRuleViolationException("FUND_BALANCE_INSUFFICIENT", "The fund balance would be negative on " + n.date() + " (" + n.balance().toPlainString() + "): a fund can never have a negative balance.",
                List.of(new Detail("firstNegativeDate", n.date().toString()), new Detail("resultingBalance", n.balance().toPlainString()), new Detail("finalBalance", finalBalance.toPlainString())));
    }

    // ------------------------------------------------------------------------------------------------ cancel
    /** Cancels (never deletes) an ACTIVE movement with a reason. Cancelling an inflow is rejected when later outflows would leave the balance negative at any date. Already cancelled: 200 replayed. */
    @Transactional
    public FundMovementResult cancel(Long accountId, Long fundId, Long movementId, String reason) {
        Actor actor = access.writer(accountId);
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessRuleViolationException("FUND_CANCEL_REASON_REQUIRED", "reason is required (max 500 characters).");
        }
        ctx.lockAccountShared(accountId);
        FundRow fund = access.visibleLocked(accountId, fundId, actor);
        MovementRow m = repository.findMovement(accountId, fundId, movementId).orElseThrow(() -> new NotFoundException("FUND_MOVEMENT_NOT_FOUND", "Fund movement was not found."));
        if (!FundRules.canMove(actor.admin(), actor.participantId(), fund.scope(), fund.ownerParticipantId(), m.type())) {
            throw new ForbiddenOperationException(FundAccess.OPERATION_NOT_ALLOWED, "You are not allowed to cancel this movement.");
        }
        if (!actor.admin() && m.participantId() != actor.participantId()) {
            throw new ForbiddenOperationException(FundAccess.OPERATION_NOT_ALLOWED, "A member can only cancel movements registered for itself.");
        }
        if ("CANCELLED".equals(m.status())) {
            return result(accountId, fund, m, actor, true);
        }
        if (fund.state() != FundState.ACTIVE) {
            throw new BusinessRuleViolationException("FUND_NOT_ACTIVE", "The fund is " + fund.state() + ": reopen it to cancel movements.");
        }
        if (fund.heldFinancialAccountId() != null) {
            repository.lockFinancialAccountShared(accountId, fund.heldFinancialAccountId());
            FaRow held = repository.findFinancialAccount(accountId, fund.heldFinancialAccountId()).orElse(null);
            if (!actor.admin() && (held == null || !java.util.Objects.equals(held.ownerParticipantId(), actor.participantId()))) {
                throw new ForbiddenOperationException(FundAccess.FINANCIAL_ACCOUNT_NOT_ALLOWED, "A member can only move a fund held in a financial account it owns.");
            }
        }
        requireNonNegative(accountId, fund, Set.of(m.id()), List.of());
        repository.cancelMovement(accountId, movementId, reason.trim(), actor.userId());
        MovementRow cancelled = repository.findMovement(accountId, fundId, movementId).orElseThrow();
        ctx.audit("FUND_MOVEMENT_CANCELLED", "FUND_MOVEMENT", movementId, accountId, map("fundId", fundId, "reason", reason.trim()), movementState(m), movementState(cancelled));
        return result(accountId, fund, cancelled, actor, false);
    }

    @Transactional(readOnly = true)
    public PageView<FundMovementView> list(Long accountId, Long fundId, String status, int page, int size) {
        Actor actor = access.reader(accountId);
        access.visible(accountId, fundId, actor);
        if (page < 0 || size < 1 || size > 200) {
            throw new BusinessRuleViolationException("PAGINATION_INVALID", "page must be >= 0 and size between 1 and 200.");
        }
        if (status != null && !status.equals("ACTIVE") && !status.equals("CANCELLED")) {
            throw new BusinessRuleViolationException("FUND_MOVEMENT_STATUS_INVALID", "status must be ACTIVE or CANCELLED.");
        }
        List<FundMovementView> content = repository.listMovements(accountId, fundId, status, page, size).stream().map(FundAssembler::movement).toList();
        long total = repository.countMovements(accountId, fundId, status);
        return new PageView<>(content, page, size, total, (int) Math.ceil(total / (double) size));
    }

    private FundMovementResult result(Long accountId, FundRow fund, MovementRow m, Actor actor, boolean replayed) {
        FundRow current = repository.findFund(accountId, fund.id()).orElse(fund);
        return new FundMovementResult(FundAssembler.movement(m), assembler.view(assembler.context(accountId, ctx.today(), CycleMode.account()), current, actor.viewer(), false), replayed);
    }

    private static java.util.Map<String, Object> movementState(MovementRow m) {
        return map("movementType", m.type().name(), "amount", m.amount(), "movementDate", m.date(), "fundingMode", m.mode().name(), "transferId", m.transferId(), "expenseId", m.expenseId(),
                "participantId", m.participantId(), "status", m.status(), "cardPaymentTransferId", m.cardPaymentTransferId());
    }
}
