package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.application.response.SimpleCardViews.CardView;
import com.easyfinance.cards.application.response.SimpleCardViews.ConsumptionView;
import com.easyfinance.cards.application.response.SimpleCardViews.Overview;
import com.easyfinance.cards.application.response.SimpleCardViews.Configuration;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.cards.application.service.CardAccess;
import com.easyfinance.cards.application.service.CardAccess.Actor;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Single read model for the simplified card screen. It never creates expenses, payments or movements. */
@Service
public class SimpleCardQueryUseCase {
    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    private final JdbcTemplate jdbc;
    private final CardAccess access;

    public SimpleCardQueryUseCase(JdbcTemplate jdbc, CardAccess access) { this.jdbc = jdbc; this.access = access; }

    @Transactional(readOnly = true)
    public Overview overview(long accountId, LocalDate asOf) {
        access.reader(accountId);
        return overviewInternal(accountId, asOf);
    }

    /** Internal read path for scheduled/system calculations; the caller has already established account scope. */
    @Transactional(readOnly = true)
    public Overview overviewForSystem(long accountId, LocalDate asOf) {
        return overviewInternal(accountId, asOf);
    }

    private Overview overviewInternal(long accountId, LocalDate asOf) {
        LocalDate day = asOf == null ? LocalDate.now(BOGOTA) : asOf;
        List<CardRow> cards = jdbc.query("""
                SELECT pm.id payment_method_id, pm.name, l.financial_account_id,
                       fa.owner_participant_id, p.display_name owner_name, t.credit_limit, t.cut_day, t.due_day, t.due_rule, t.due_days
                FROM payment_methods pm
                LEFT JOIN LATERAL (
                    SELECT l.financial_account_id FROM payment_method_account_links l
                    WHERE l.account_id=pm.account_id AND l.payment_method_id=pm.id AND l.status='ACTIVE'
                      AND l.effective_to IS NULL ORDER BY l.id DESC LIMIT 1
                ) l ON TRUE
                LEFT JOIN financial_accounts fa ON fa.account_id=pm.account_id AND fa.id=l.financial_account_id
                LEFT JOIN participants p ON p.id=fa.owner_participant_id
                LEFT JOIN LATERAL (
                    SELECT credit_limit, cut_day, due_day, due_rule, due_days FROM card_terms t
                    WHERE t.account_id=pm.account_id AND t.status='ACTIVE' AND t.effective_to IS NULL
                      AND ((t.payment_method_id=pm.id) OR (t.payment_method_id IS NULL AND t.financial_account_id=l.financial_account_id))
                    ORDER BY CASE WHEN t.payment_method_id=pm.id THEN 0 ELSE 1 END, t.effective_from DESC, t.id DESC LIMIT 1
                ) t ON TRUE
                WHERE pm.account_id=? AND pm.type='CREDIT_CARD' AND pm.status='ACTIVE'
                ORDER BY pm.id""", (rs, n) -> new CardRow(rs.getLong("payment_method_id"), rs.getString("name"), nullable(rs, "financial_account_id"),
                nullable(rs, "owner_participant_id"), rs.getString("owner_name"), rs.getBigDecimal("credit_limit"), rs.getObject("cut_day", Integer.class), rs.getObject("due_day", Integer.class), rs.getString("due_rule"), rs.getObject("due_days", Integer.class)), accountId);
        return new Overview(day, cards.stream().map(c -> view(accountId, c, day)).toList());
    }

    @Transactional
    public Configuration configure(long accountId, long paymentMethodId, BigDecimal limit, int cutDay, int paymentDay) {
        Actor actor = access.writer(accountId);
        if (limit == null || limit.signum() <= 0 || cutDay < 1 || cutDay > 31 || paymentDay < 1 || paymentDay > 31) {
            throw new BusinessRuleViolationException("CARD_CONFIGURATION_INVALID", "Cupo y días de corte/pago deben ser válidos.");
        }
        CardRow card = jdbc.query("SELECT pm.id payment_method_id, pm.name, l.financial_account_id, fa.owner_participant_id, p.display_name owner_name, NULL::numeric credit_limit, NULL::smallint cut_day, NULL::smallint due_day, NULL::text due_rule, NULL::smallint due_days FROM payment_methods pm LEFT JOIN LATERAL (SELECT financial_account_id FROM payment_method_account_links WHERE account_id=pm.account_id AND payment_method_id=pm.id AND status='ACTIVE' AND effective_to IS NULL ORDER BY id DESC LIMIT 1) l ON TRUE LEFT JOIN financial_accounts fa ON fa.account_id=pm.account_id AND fa.id=l.financial_account_id LEFT JOIN participants p ON p.id=fa.owner_participant_id WHERE pm.account_id=? AND pm.id=? AND pm.type='CREDIT_CARD' AND pm.status='ACTIVE'",
                (rs, n) -> new CardRow(rs.getLong(1), rs.getString(2), nullable(rs, "financial_account_id"), nullable(rs, "owner_participant_id"), rs.getString("owner_name"), null, null, null, null, null), accountId, paymentMethodId).stream().findFirst()
                .orElseThrow(() -> new BusinessRuleViolationException("CARD_PAYMENT_METHOD_NOT_FOUND", "El medio de pago no es una tarjeta activa."));
        if (!actor.admin() && (card.ownerParticipantId == null || !java.util.Objects.equals(card.ownerParticipantId, actor.participantId()))) {
            throw new ForbiddenOperationException(CardAccess.NOT_ALLOWED, "Solo el administrador o el titular de la tarjeta puede configurarla.");
        }
        LocalDate from = LocalDate.now(BOGOTA);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('simple_card_config:' || ?::text || ':' || ?::text, 0))", rs -> {}, accountId, paymentMethodId);
        ExistingTerms existing = jdbc.query("SELECT id,effective_from,credit_limit,cut_day,due_day FROM card_terms WHERE account_id=? AND status='ACTIVE' AND effective_to IS NULL AND (payment_method_id=? OR (payment_method_id IS NULL AND financial_account_id=?)) ORDER BY effective_from DESC,id DESC LIMIT 1",
                (rs,n) -> new ExistingTerms(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getBigDecimal(3), rs.getInt(4), rs.getInt(5)), accountId, paymentMethodId, card.financialAccountId).stream().findFirst().orElse(null);
        if (existing != null && existing.effectiveFrom.equals(from) && limit.compareTo(existing.limit) == 0 && cutDay == existing.cutDay && paymentDay == existing.dueDay) {
            return new Configuration(paymentMethodId, limit, cutDay, paymentDay);
        }
        if (existing != null) {
            LocalDate close = existing.effectiveFrom.equals(from) ? from : from.minusDays(1);
            jdbc.update("UPDATE card_terms SET effective_to=?, status='CANCELLED', closed_at=NOW() WHERE id=? AND account_id=?", Date.valueOf(close), existing.id, accountId);
        }
        // The predecessor id makes A -> B -> A a new historical version while an exact replay
        // of the current version still returns above without writing.
        String key = "simple-card-" + paymentMethodId + "-" + from + "-" + limit.stripTrailingZeros() + "-" + cutDay + "-" + paymentDay + "-rev-" + (existing == null ? 0 : existing.id);
        jdbc.update("INSERT INTO card_terms(account_id,financial_account_id,payment_method_id,effective_from,credit_limit,cut_rule,cut_day,due_rule,due_day,source,idempotency_key,request_hash) VALUES(?,?,?,?,?,'FIXED_DAY',?,'FIXED_DAY',?,'DECLARED',?,?)",
                accountId, linkedFinancialAccount(accountId, paymentMethodId), paymentMethodId, Date.valueOf(from), limit, cutDay, paymentDay,
                key, "simple-card-config-" + limit + "-" + cutDay + "-" + paymentDay);
        return new Configuration(paymentMethodId, limit, cutDay, paymentDay);
    }

    private CardView view(long accountId, CardRow c, LocalDate asOf) {
        List<ExpenseRow> rows = jdbc.query("""
                SELECT e.id,e.description,e.amount,e.payment_state,e.expense_type,e.expense_date,
                       d.id debt_id, d.installment_count, COALESCE(d.remaining_amount,0) capital_pending, COALESCE(d.installment_amount,0) next_installment,
                       d.state debt_state, d.start_date debt_start, d.end_date debt_end,
                       COALESCE((SELECT SUM(dp.capital_amount) FROM debt_payments dp WHERE dp.account_id=d.account_id AND dp.debt_id=d.id AND dp.status='ACTIVE'),0) capital_paid
                FROM expenses e LEFT JOIN debts d ON d.account_id=e.account_id AND d.origin_expense_id=e.id
                WHERE e.account_id=? AND e.payment_method_id=?
                  AND e.expense_date <= ?
                  AND (e.status='ACTIVE' OR (d.id IS NOT NULL AND d.state NOT IN ('PAID','CANCELLED')))
                ORDER BY e.expense_date,e.id""", (rs,n) -> new ExpenseRow(rs.getLong("id"),rs.getString("description"),rs.getBigDecimal("amount"),rs.getString("payment_state"),rs.getString("expense_type"),rs.getObject("expense_date", LocalDate.class),nullable(rs,"debt_id"),rs.getObject("installment_count",Integer.class),rs.getBigDecimal("capital_pending"),rs.getBigDecimal("next_installment"),rs.getString("debt_state"),rs.getObject("debt_start", LocalDate.class),rs.getObject("debt_end",LocalDate.class),rs.getBigDecimal("capital_paid")), accountId,c.paymentMethodId, Date.valueOf(asOf));
        Cycle cycle = cycle(asOf, c.cutDay, c.dueDay, c.dueRule, c.dueDays);
        List<Long> debtIds = rows.stream().map(ExpenseRow::debtId).filter(java.util.Objects::nonNull).distinct().toList();
        java.util.Map<Long,List<PaymentRow>> payments = new java.util.HashMap<>();
        for (Long debtId : debtIds) payments.put(debtId, jdbc.query("SELECT payment_date,payment_type,amount FROM debt_payments WHERE account_id=? AND debt_id=? AND status='ACTIVE' AND payment_date <= ? ORDER BY payment_date,id", (rs,n) -> new PaymentRow(rs.getObject("payment_date", LocalDate.class), rs.getString("payment_type"), rs.getBigDecimal("amount")), accountId, debtId, Date.valueOf(asOf)));
        BigDecimal debt = BigDecimal.ZERO, reserved = BigDecimal.ZERO, pending = BigDecimal.ZERO, next = cycle.paymentDate == null ? null : BigDecimal.ZERO, openCycle = cycle.paymentDate == null ? null : BigDecimal.ZERO;
        List<ConsumptionView> out = new ArrayList<>();
        for (ExpenseRow r : rows) {
            boolean installment = "INSTALLMENT".equals(r.type);
            BigDecimal amount = installment ? ("PAID".equals(r.debtState) || "CANCELLED".equals(r.debtState) ? BigDecimal.ZERO : r.capital.max(BigDecimal.ZERO)) : ("PAID".equals(r.state) ? BigDecimal.ZERO : r.amount);
            if (amount.signum() == 0) continue;
            debt = debt.add(amount);
            if (installment) {
                Obligation obligation = obligationFor(r, asOf, cycle, payments.getOrDefault(r.debtId, List.of()));
                if ("IN_POCKET".equals(r.state) || "IN_BOLSILLO".equals(r.state)) reserved = reserved.add(obligation.reservation()); else pending = pending.add(obligation.reservation());
                if (next != null) next = next.add(obligation.priorCycle());
                if (openCycle != null) openCycle = openCycle.add(obligation.openCycle());
            } else {
                if ("IN_POCKET".equals(r.state) || "IN_BOLSILLO".equals(r.state)) reserved = reserved.add(r.amount); else pending = pending.add(r.amount);
                if (next != null && !r.date.isAfter(asOf) && r.date.isBefore(cycle.start) && !"PAID".equals(r.state)) next = next.add(r.amount);
                if (openCycle != null && !r.date.isBefore(cycle.start) && r.date.isBefore(cycle.nextCut) && !"PAID".equals(r.state)) openCycle = openCycle.add(r.amount);
            }
            out.add(new ConsumptionView(r.id,r.description,r.amount,r.state,installment,r.capital,r.nextInstallment,r.date));
        }
        LocalDate nextPaymentDate = next == null || next.signum() == 0 ? null : cycle.previousPaymentDate;
        boolean historicalExact = asOf.equals(LocalDate.now(BOGOTA));
        List<String> limitations = historicalExact ? List.of() : List.of("La deuda operativa usa el estado actual de las deudas; no existe reconstrucción histórica exacta para la fecha consultada.");
        return new CardView(c.paymentMethodId,c.financialAccountId,c.name,c.ownerParticipantId,c.ownerName,c.limit,debt,reserved,pending,next,nextPaymentDate,openCycle,cycle.nextCut,cycle.paymentDate,cycle.start,cycle.nextCut == null ? null : cycle.nextCut.minusDays(1),c.cutDay,c.dueDay,c.cutDay!=null&&c.dueDay!=null,out,historicalExact,limitations);
    }

    private Obligation obligationFor(ExpenseRow r, LocalDate asOf, Cycle cycle, List<PaymentRow> payments) {
        if (r.debtStart == null || r.nextInstallment.signum() <= 0 || cycle.paymentDate == null || r.installmentCount == null) return Obligation.ZERO;
        List<InstallmentSlot> schedule = new ArrayList<>();
        for (int i = 0; i < r.installmentCount; i++) {
            LocalDate due = r.debtStart.plusMonths(i);
            if (!due.isBefore(cycle.nextCut)) break;
            schedule.add(new InstallmentSlot(due, r.nextInstallment));
        }
        // The debt application is FIFO over the effective schedule: a payment can be early, late or partial.
        for (PaymentRow payment : payments.stream().filter(p -> "INSTALLMENT".equals(p.type) && !p.date.isAfter(cycle.paymentDate)).toList()) {
            BigDecimal unapplied = payment.amount;
            for (InstallmentSlot slot : schedule) {
                if (unapplied.signum() == 0) break;
                BigDecimal applied = slot.outstanding.min(unapplied);
                slot.outstanding = slot.outstanding.subtract(applied);
                unapplied = unapplied.subtract(applied);
            }
        }
        BigDecimal prior = BigDecimal.ZERO, open = BigDecimal.ZERO, reservation = BigDecimal.ZERO;
        for (InstallmentSlot slot : schedule) {
            if (slot.outstanding.signum() == 0) continue;
            if (slot.due.isBefore(cycle.start)) prior = prior.add(slot.outstanding);
            else open = open.add(slot.outstanding);
            if (reservation.signum() == 0) reservation = slot.outstanding;
        }
        BigDecimal capital = r.capital.max(BigDecimal.ZERO);
        return new Obligation(prior.min(capital), open.min(capital), reservation.min(capital));
    }

    static Cycle cycle(LocalDate asOf, Integer cutDay, Integer paymentDay) {
        return cycle(asOf, cutDay, paymentDay, null, null);
    }

    static Cycle cycle(LocalDate asOf, Integer cutDay, Integer paymentDay, String dueRule, Integer dueDays) {
        boolean daysAfterCut = "DAYS_AFTER_CUT".equals(dueRule) && dueDays != null;
        if (cutDay == null || (!daysAfterCut && paymentDay == null)) return new Cycle(null,null,null,null);
        YearMonth month = YearMonth.from(asOf);
        LocalDate cut = month.atDay(Math.min(cutDay, month.lengthOfMonth()));
        LocalDate start = asOf.compareTo(cut) >= 0 ? cut : month.minusMonths(1).atDay(Math.min(cutDay, month.minusMonths(1).lengthOfMonth()));
        LocalDate nextCut = start.plusMonths(1).withDayOfMonth(Math.min(cutDay, start.plusMonths(1).lengthOfMonth()));
        YearMonth payMonth = YearMonth.from(nextCut);
        if (!daysAfterCut && paymentDay <= cutDay) payMonth = payMonth.plusMonths(1);
        LocalDate paymentDate;
        LocalDate previousPaymentDate;
        if (daysAfterCut) {
            paymentDate = nextCut.plusDays(dueDays);
            previousPaymentDate = start.plusDays(dueDays);
        } else {
            paymentDate = payMonth.atDay(Math.min(paymentDay,payMonth.lengthOfMonth()));
            previousPaymentDate = paymentDate.minusMonths(1);
        }
        return new Cycle(start,nextCut,paymentDate,previousPaymentDate);
    }

    private Long linkedFinancialAccount(long accountId, long paymentMethodId) { return jdbc.query("SELECT financial_account_id FROM payment_method_account_links WHERE account_id=? AND payment_method_id=? AND status='ACTIVE' AND effective_to IS NULL ORDER BY id DESC LIMIT 1", rs -> rs.next() ? rs.getLong(1) : null, accountId,paymentMethodId); }
    private static Long nullable(java.sql.ResultSet rs, String col) throws java.sql.SQLException { long x=rs.getLong(col); return rs.wasNull()?null:x; }
    record CardRow(long paymentMethodId,String name,Long financialAccountId,Long ownerParticipantId,String ownerName,BigDecimal limit,Integer cutDay,Integer dueDay,String dueRule,Integer dueDays) {}
    record ExistingTerms(long id,LocalDate effectiveFrom,BigDecimal limit,int cutDay,int dueDay) {}
    record ExpenseRow(long id,String description,BigDecimal amount,String state,String type,LocalDate date,Long debtId,Integer installmentCount,BigDecimal capital,BigDecimal nextInstallment,String debtState,LocalDate debtStart,LocalDate debtEnd,BigDecimal capitalPaid) {}
    record PaymentRow(LocalDate date,String type,BigDecimal amount) {}
    static final class InstallmentSlot {
        final LocalDate due;
        BigDecimal outstanding;
        InstallmentSlot(LocalDate due, BigDecimal outstanding) { this.due = due; this.outstanding = outstanding; }
    }
    record Obligation(BigDecimal priorCycle,BigDecimal openCycle,BigDecimal reservation) { static final Obligation ZERO = new Obligation(BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO); }
    record Cycle(LocalDate start,LocalDate nextCut,LocalDate paymentDate,LocalDate previousPaymentDate) {}
}
