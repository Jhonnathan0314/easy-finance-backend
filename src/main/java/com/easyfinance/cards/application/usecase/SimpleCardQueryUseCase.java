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
        LocalDate day = asOf == null ? LocalDate.now(BOGOTA) : asOf;
        List<CardRow> cards = jdbc.query("""
                SELECT pm.id payment_method_id, pm.name, l.financial_account_id,
                       fa.owner_participant_id, p.display_name owner_name, t.credit_limit, t.cut_day, t.due_day
                FROM payment_methods pm
                LEFT JOIN LATERAL (
                    SELECT l.financial_account_id FROM payment_method_account_links l
                    WHERE l.account_id=pm.account_id AND l.payment_method_id=pm.id AND l.status='ACTIVE'
                      AND l.effective_to IS NULL ORDER BY l.id DESC LIMIT 1
                ) l ON TRUE
                LEFT JOIN financial_accounts fa ON fa.account_id=pm.account_id AND fa.id=l.financial_account_id
                LEFT JOIN participants p ON p.id=fa.owner_participant_id
                LEFT JOIN LATERAL (
                    SELECT credit_limit, cut_day, due_day FROM card_terms t
                    WHERE t.account_id=pm.account_id AND t.status='ACTIVE' AND t.effective_to IS NULL
                      AND ((t.payment_method_id=pm.id) OR (t.payment_method_id IS NULL AND t.financial_account_id=l.financial_account_id))
                    ORDER BY CASE WHEN t.payment_method_id=pm.id THEN 0 ELSE 1 END, t.effective_from DESC, t.id DESC LIMIT 1
                ) t ON TRUE
                WHERE pm.account_id=? AND pm.type='CREDIT_CARD' AND pm.status='ACTIVE'
                ORDER BY pm.id""", (rs, n) -> new CardRow(rs.getLong("payment_method_id"), rs.getString("name"), nullable(rs, "financial_account_id"),
                nullable(rs, "owner_participant_id"), rs.getString("owner_name"), rs.getBigDecimal("credit_limit"), rs.getObject("cut_day", Integer.class), rs.getObject("due_day", Integer.class)), accountId);
        return new Overview(day, cards.stream().map(c -> view(accountId, c, day)).toList());
    }

    @Transactional
    public Configuration configure(long accountId, long paymentMethodId, BigDecimal limit, int cutDay, int paymentDay) {
        Actor actor = access.writer(accountId);
        if (limit == null || limit.signum() <= 0 || cutDay < 1 || cutDay > 31 || paymentDay < 1 || paymentDay > 31) {
            throw new BusinessRuleViolationException("CARD_CONFIGURATION_INVALID", "Cupo y días de corte/pago deben ser válidos.");
        }
        CardRow card = jdbc.query("SELECT pm.id payment_method_id, pm.name, l.financial_account_id, fa.owner_participant_id, p.display_name owner_name, NULL::numeric credit_limit, NULL::smallint cut_day, NULL::smallint due_day FROM payment_methods pm LEFT JOIN LATERAL (SELECT financial_account_id FROM payment_method_account_links WHERE account_id=pm.account_id AND payment_method_id=pm.id AND status='ACTIVE' AND effective_to IS NULL ORDER BY id DESC LIMIT 1) l ON TRUE LEFT JOIN financial_accounts fa ON fa.account_id=pm.account_id AND fa.id=l.financial_account_id LEFT JOIN participants p ON p.id=fa.owner_participant_id WHERE pm.account_id=? AND pm.id=? AND pm.type='CREDIT_CARD' AND pm.status='ACTIVE'",
                (rs, n) -> new CardRow(rs.getLong(1), rs.getString(2), nullable(rs, "financial_account_id"), nullable(rs, "owner_participant_id"), rs.getString("owner_name"), null, null, null), accountId, paymentMethodId).stream().findFirst()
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
        String key = "simple-card-" + paymentMethodId + "-" + from + "-" + limit.stripTrailingZeros() + "-" + cutDay + "-" + paymentDay;
        jdbc.update("INSERT INTO card_terms(account_id,financial_account_id,payment_method_id,effective_from,credit_limit,cut_rule,cut_day,due_rule,due_day,source,idempotency_key,request_hash) VALUES(?,?,?,?,?,'FIXED_DAY',?,'FIXED_DAY',?,'DECLARED',?,?)",
                accountId, linkedFinancialAccount(accountId, paymentMethodId), paymentMethodId, Date.valueOf(from), limit, cutDay, paymentDay,
                key, "simple-card-config-" + limit + "-" + cutDay + "-" + paymentDay);
        return new Configuration(paymentMethodId, limit, cutDay, paymentDay);
    }

    private CardView view(long accountId, CardRow c, LocalDate asOf) {
        List<ExpenseRow> rows = jdbc.query("""
                SELECT e.id,e.description,e.amount,e.payment_state,e.expense_type,e.expense_date,
                       COALESCE(d.remaining_amount,0) capital_pending, COALESCE(d.installment_amount,0) next_installment,
                       d.state debt_state, d.start_date debt_start, d.end_date debt_end,
                       COALESCE((SELECT SUM(dp.capital_amount) FROM debt_payments dp WHERE dp.account_id=d.account_id AND dp.debt_id=d.id AND dp.status='ACTIVE'),0) capital_paid
                FROM expenses e LEFT JOIN debts d ON d.account_id=e.account_id AND d.origin_expense_id=e.id
                WHERE e.account_id=? AND e.payment_method_id=?
                  AND (e.status='ACTIVE' OR (d.id IS NOT NULL AND d.state NOT IN ('PAID','CANCELLED')))
                ORDER BY e.expense_date,e.id""", (rs,n) -> new ExpenseRow(rs.getLong(1),rs.getString(2),rs.getBigDecimal(3),rs.getString(4),rs.getString(5),rs.getDate(6).toLocalDate(),rs.getBigDecimal(7),rs.getBigDecimal(8),rs.getString(9),rs.getDate(10)==null?null:rs.getDate(10).toLocalDate(),rs.getDate(11)==null?null:rs.getDate(11).toLocalDate(),rs.getBigDecimal(12)), accountId,c.paymentMethodId);
        Cycle cycle = cycle(asOf, c.cutDay, c.dueDay);
        BigDecimal debt = BigDecimal.ZERO, reserved = BigDecimal.ZERO, pending = BigDecimal.ZERO, next = BigDecimal.ZERO, openCycle = BigDecimal.ZERO;
        List<ConsumptionView> out = new ArrayList<>();
        for (ExpenseRow r : rows) {
            boolean installment = "INSTALLMENT".equals(r.type);
            BigDecimal amount = installment ? ("PAID".equals(r.debtState) || "CANCELLED".equals(r.debtState) ? BigDecimal.ZERO : r.capital.max(BigDecimal.ZERO)) : ("PAID".equals(r.state) ? BigDecimal.ZERO : r.amount);
            if (amount.signum() == 0) continue;
            debt = debt.add(amount);
            if ("IN_POCKET".equals(r.state) || "IN_BOLSILLO".equals(r.state)) reserved = reserved.add(amount); else pending = pending.add(amount);
            if (installment) {
                BigDecimal obligation = obligationFor(r, asOf, cycle);
                next = next.add(obligation);
                if (cycle.start != null && r.debtStart != null && !r.debtStart.isBefore(cycle.start) && r.debtStart.isBefore(cycle.nextCut)) openCycle = openCycle.add(obligation);
            }
            out.add(new ConsumptionView(r.id,r.description,r.amount,r.state,installment,r.capital,r.nextInstallment,r.date));
        }
        if (cycle.start != null) for (ExpenseRow r : rows) if (!r.date.isBefore(cycle.start) && r.date.isBefore(cycle.nextCut) && !"INSTALLMENT".equals(r.type) && !"PAID".equals(r.state)) { next = next.add(r.amount); openCycle = openCycle.add(r.amount); }
        return new CardView(c.paymentMethodId,c.financialAccountId,c.name,c.ownerParticipantId,c.ownerName,c.limit,debt,reserved,pending,next,openCycle,cycle.nextCut,cycle.paymentDate,cycle.start,cycle.nextCut == null ? null : cycle.nextCut.minusDays(1),c.cutDay,c.dueDay,c.cutDay!=null&&c.dueDay!=null,out);
    }

    private BigDecimal obligationFor(ExpenseRow r, LocalDate asOf, Cycle cycle) {
        if (r.debtStart == null || r.nextInstallment.signum() <= 0 || cycle.nextCut == null) return BigDecimal.ZERO;
        return installmentObligation(r.debtStart, asOf, r.nextInstallment, r.capitalPaid, r.capital);
    }

    static BigDecimal installmentObligation(LocalDate debtStart, LocalDate asOf, BigDecimal installment,
                                            BigDecimal capitalPaid, BigDecimal capitalPending) {
        if (debtStart == null || installment == null || installment.signum() <= 0 || capitalPending == null) return BigDecimal.ZERO;
        long elapsed = java.time.temporal.ChronoUnit.MONTHS.between(YearMonth.from(debtStart), YearMonth.from(asOf)) + 1;
        long paid = capitalPaid == null ? 0 : capitalPaid.divide(installment, 0, java.math.RoundingMode.DOWN).longValue();
        long due = Math.max(0, elapsed - paid);
        return installment.multiply(BigDecimal.valueOf(due)).min(capitalPending.max(BigDecimal.ZERO));
    }

    static Cycle cycle(LocalDate asOf, Integer cutDay, Integer paymentDay) {
        if (cutDay == null || paymentDay == null) return new Cycle(null,null,null);
        YearMonth month = YearMonth.from(asOf);
        LocalDate cut = month.atDay(Math.min(cutDay, month.lengthOfMonth()));
        LocalDate start = asOf.compareTo(cut) >= 0 ? cut : month.minusMonths(1).atDay(Math.min(cutDay, month.minusMonths(1).lengthOfMonth()));
        LocalDate nextCut = start.plusMonths(1).withDayOfMonth(Math.min(cutDay, start.plusMonths(1).lengthOfMonth()));
        YearMonth payMonth = YearMonth.from(nextCut);
        if (paymentDay <= cutDay) payMonth = payMonth.plusMonths(1);
        return new Cycle(start,nextCut,payMonth.atDay(Math.min(paymentDay,payMonth.lengthOfMonth())));
    }

    private Long linkedFinancialAccount(long accountId, long paymentMethodId) { return jdbc.query("SELECT financial_account_id FROM payment_method_account_links WHERE account_id=? AND payment_method_id=? AND status='ACTIVE' AND effective_to IS NULL ORDER BY id DESC LIMIT 1", rs -> rs.next() ? rs.getLong(1) : null, accountId,paymentMethodId); }
    private static Long nullable(java.sql.ResultSet rs, String col) throws java.sql.SQLException { long x=rs.getLong(col); return rs.wasNull()?null:x; }
    record CardRow(long paymentMethodId,String name,Long financialAccountId,Long ownerParticipantId,String ownerName,BigDecimal limit,Integer cutDay,Integer dueDay) {}
    record ExistingTerms(long id,LocalDate effectiveFrom,BigDecimal limit,int cutDay,int dueDay) {}
    record ExpenseRow(long id,String description,BigDecimal amount,String state,String type,LocalDate date,BigDecimal capital,BigDecimal nextInstallment,String debtState,LocalDate debtStart,LocalDate debtEnd,BigDecimal capitalPaid) {}
    record Cycle(LocalDate start,LocalDate nextCut,LocalDate paymentDate) {}
}
