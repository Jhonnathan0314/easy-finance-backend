package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.application.port.out.CardRepositoryPort;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.CardExpense;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.MovementRow;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.NewMovement;
import com.easyfinance.cards.application.response.CardViews.MovementPage;
import com.easyfinance.cards.application.response.CardViews.MovementView;
import com.easyfinance.cards.application.service.CardAccess;
import com.easyfinance.cards.application.service.CardAccess.Actor;
import com.easyfinance.cards.domain.CardRules;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Card movements (rule F): charges the bank adds (interest, fees, insurance, tax...) and credits (refund, reversal, other credit). A charge is either NEW_CHARGE (an additional liability) or
 * CLASSIFY_EXISTING_EXPENSE (it classifies part of a card expense that already exists, so it does NOT add liability a second time). A REFUND points to the expense of origin, counts on its own date and
 * its accumulated amount never exceeds the effective amount of the expense. Payments are NOT movements: they are LIABILITY_PAYMENT transfers.
 * Lock order: account FOR SHARE -> idempotency key -> card financial account FOR UPDATE -> referenced expense FOR UPDATE.
 */
@Service
public class CardMovementUseCase {

    public record CreateMovement(String kind, String recordingMode, BigDecimal amount, LocalDate movementDate, Long expenseId, String reversedKind, String description, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final CardAccess access;
    private final CardRepositoryPort repository;
    private final LiquidityRepositoryPort liquidity;
    private com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard;

    /** EF-12: the part of an expense that an asset capitalization reclassifies cannot be refunded / classified again (one accumulated guard, both directions). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAssetGuard(com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard) {
        this.assetGuard = assetGuard;
    }

    public CardMovementUseCase(LiquidityContext ctx, CardAccess access, CardRepositoryPort repository, LiquidityRepositoryPort liquidity) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.liquidity = liquidity;
    }

    static MovementView view(MovementRow r, boolean replayed) {
        List<Warning> warnings = new ArrayList<>();
        if (CardRules.classificationPending(r.kind())) {
            warnings.add(new Warning("OTHER_CREDIT".equals(r.kind()) ? "UNCLASSIFIED_CARD_CREDIT" : "CARD_CHARGE_CLASSIFICATION_PENDING",
                    "The movement is not classified economically yet.", Map.of()));
        }
        return new MovementView(r.id(), r.financialAccountId(), r.kind(), r.direction(), r.recordingMode(), r.amount(), r.date(), r.expenseId(), r.reversedKind(), r.statementId(), r.description(),
                CardRules.classify(r.kind(), r.reversedKind()).name(), r.status(), r.cancelReason(), r.createdAt(), replayed, warnings);
    }

    @Transactional
    public MovementView create(Long accountId, Long financialAccountId, CreateMovement c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        String kind = c.kind() == null ? null : c.kind().toUpperCase();
        String direction = CardRules.direction(kind);
        String mode = c.recordingMode() == null ? "NEW_CHARGE" : c.recordingMode().toUpperCase();
        if (!mode.equals("NEW_CHARGE") && !mode.equals("CLASSIFY_EXISTING_EXPENSE")) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_INVALID", "recordingMode must be NEW_CHARGE or CLASSIFY_EXISTING_EXPENSE.");
        }
        if (mode.equals("CLASSIFY_EXISTING_EXPENSE") && !direction.equals("CHARGE")) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_INVALID", "CLASSIFY_EXISTING_EXPENSE only applies to charges (interest, fees, insurance, tax, other charge).");
        }
        BigDecimal amount = CardSupport.amount(c.amount(), "CARD_MOVEMENT_INVALID", "amount", true);
        String reversed = c.reversedKind() == null ? null : c.reversedKind().toUpperCase();
        if ("CHARGE_REVERSAL".equals(kind)) {
            if (reversed == null || !CardRules.CHARGE_KINDS.contains(reversed)) {
                throw new BusinessRuleViolationException("CARD_REVERSAL_KIND_REQUIRED", "reversedKind is required with CHARGE_REVERSAL and must be a charge kind.");
            }
        } else if (reversed != null) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_INVALID", "reversedKind only applies to CHARGE_REVERSAL.");
        }
        boolean needsExpense = "REFUND".equals(kind) || mode.equals("CLASSIFY_EXISTING_EXPENSE");
        if ("REFUND".equals(kind) && c.expenseId() == null) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_REFUND_REQUIRES_EXPENSE", "A REFUND must reference the card expense it refunds (expenseId).");
        }
        if (needsExpense && c.expenseId() == null) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_INVALID", "expenseId is required with REFUND and CLASSIFY_EXISTING_EXPENSE.");
        }
        if (!needsExpense && c.expenseId() != null) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_INVALID", "expenseId is only allowed with REFUND or CLASSIFY_EXISTING_EXPENSE.");
        }
        String description = CardSupport.text(c.description(), 300, "CARD_MOVEMENT_INVALID", "description");
        LocalDate date = c.movementDate() == null ? ctx.today() : c.movementDate();
        if (date.isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_INVALID", "movementDate cannot be after today (" + ctx.today() + ").");
        }
        FaRow card = access.card(accountId, financialAccountId);
        access.requireMayWrite(actor, card);
        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "MOVEMENT", key);
        repository.lockCard(accountId, financialAccountId);
        String hash = CardSupport.hash("movement", financialAccountId, kind, mode, amount, c.movementDate(), c.expenseId(), reversed, description);
        MovementRow existing = repository.movementByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(existing, true);
        }
        OpeningRow opening = liquidity.activeOpening(accountId, financialAccountId).orElseThrow(
                () -> new BusinessRuleViolationException("ACCOUNT_NOT_INITIALIZED", "The card has no opening balance: register it before recording card movements."));
        if (!"ACTIVE".equals(card.status())) {
            // an inactive card is still writable for its residual liability, but not with new purchases: only charges/credits of the bank are meaningful
            // (kept permissive: the liability must be able to be settled)
        }
        if (!date.isAfter(opening.balanceDate())) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_BEFORE_OPENING", "movementDate (" + date + ") must be after the opening date of the card (" + opening.balanceDate() + "): the opening already includes it.");
        }
        Long expenseId = null;
        if (needsExpense) {
            CardExpense expense = repository.cardExpense(accountId, c.expenseId(), true).orElseThrow(
                    () -> new BusinessRuleViolationException("CARD_EXPENSE_INVALID", "The expense does not exist or is not paid with a credit card."));
            if (expense.resolvedFinancialAccountId() == null || !expense.resolvedFinancialAccountId().equals(financialAccountId)) {
                throw new BusinessRuleViolationException("CARD_EXPENSE_INVALID", "The expense is not charged to this card.");
            }
            expenseId = expense.id();
            if ("REFUND".equals(kind)) {
                if (date.isBefore(expense.date())) {
                    throw new BusinessRuleViolationException("CARD_REFUND_BEFORE_EXPENSE", "The refund date cannot be before the date of the expense (" + expense.date() + ").");
                }
                BigDecimal refunded = repository.refundedFor(accountId, expenseId, null).add(assetGuard == null ? BigDecimal.ZERO : assetGuard.capitalizedOnExpense(accountId, expenseId));
                if (!CardRules.fits(expense.effective(), refunded, amount)) {
                    throw new ConflictException("CARD_REFUND_EXCEEDS_EXPENSE", "The accumulated refunds (" + refunded.add(amount) + ") would exceed the effective amount of the expense (" + expense.effective() + ").");
                }
            } else {
                date = expense.date();
                if (date.compareTo(opening.balanceDate()) <= 0) {
                    throw new BusinessRuleViolationException("CARD_MOVEMENT_BEFORE_OPENING", "The expense is dated on or before the opening of the card: it cannot be classified.");
                }
                BigDecimal classified = repository.classifiedFor(accountId, expenseId, null).add(assetGuard == null ? BigDecimal.ZERO : assetGuard.capitalizedOnExpense(accountId, expenseId));
                if (!CardRules.fits(expense.effective(), classified, amount)) {
                    throw new ConflictException("CARD_CLASSIFICATION_EXCEEDS_EXPENSE", "The accumulated classified amount (" + classified.add(amount) + ") would exceed the effective amount of the expense ("
                            + expense.effective() + ").");
                }
            }
        }
        MovementRow created = repository.insertMovement(accountId, financialAccountId, new NewMovement(kind, direction, mode, amount, date, expenseId, reversed, null, description), key, hash, actor.userId());
        ctx.audit("CARD_MOVEMENT_CREATED", "CARD_MOVEMENT", created.id(), accountId, map("financialAccountId", financialAccountId, "kind", kind, "recordingMode", mode, "expenseId", expenseId), null,
                map("amount", amount, "movementDate", date, "reversedKind", reversed));
        return view(created, false);
    }

    @Transactional
    public MovementView cancel(Long accountId, Long financialAccountId, Long movementId, String reason) {
        Actor actor = access.writer(accountId);
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessRuleViolationException("CARD_MOVEMENT_REASON_REQUIRED", "reason is required (max 500 characters).");
        }
        FaRow card = access.card(accountId, financialAccountId);
        access.requireMayWrite(actor, card);
        ctx.lockAccountShared(accountId);
        repository.lockCard(accountId, financialAccountId);
        MovementRow m = repository.findMovement(accountId, financialAccountId, movementId).orElseThrow(() -> new NotFoundException("CARD_MOVEMENT_NOT_FOUND", "Card movement was not found."));
        if ("CANCELLED".equals(m.status())) {
            return view(m, true);
        }
        repository.cancelMovement(accountId, movementId, reason.trim(), actor.userId());
        MovementRow cancelled = repository.findMovement(accountId, financialAccountId, movementId).orElseThrow();
        ctx.audit("CARD_MOVEMENT_CANCELLED", "CARD_MOVEMENT", movementId, accountId, map("financialAccountId", financialAccountId, "reason", reason.trim()),
                map("kind", m.kind(), "amount", m.amount(), "status", m.status()), map("status", cancelled.status()));
        return view(cancelled, false);
    }

    @Transactional(readOnly = true)
    public MovementPage list(Long accountId, Long financialAccountId, LocalDate from, LocalDate to, String kind, String status, int page, int size) {
        access.reader(accountId);
        access.card(accountId, financialAccountId);
        if (page < 0 || size < 1 || size > 200) {
            throw new BusinessRuleViolationException("PAGINATION_INVALID", "page must be >= 0 and size between 1 and 200.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new BusinessRuleViolationException("DATE_RANGE_INVALID", "from cannot be after to.");
        }
        String k = kind == null ? null : kind.toUpperCase();
        String s = status == null ? null : status.toUpperCase();
        List<MovementView> content = repository.listMovements(accountId, financialAccountId, from, to, k, s, page, size).stream().map(r -> view(r, false)).toList();
        long total = repository.countMovements(accountId, financialAccountId, from, to, k, s);
        return new MovementPage(content, page, size, total, (int) Math.ceil(total / (double) size));
    }

    @Transactional(readOnly = true)
    public MovementView get(Long accountId, Long financialAccountId, Long movementId) {
        access.reader(accountId);
        access.card(accountId, financialAccountId);
        return view(repository.findMovement(accountId, financialAccountId, movementId).orElseThrow(() -> new NotFoundException("CARD_MOVEMENT_NOT_FOUND", "Card movement was not found.")), false);
    }
}
