package com.easyfinance.alerts.application.usecase;

import com.easyfinance.alerts.application.response.AlertViews;
import com.easyfinance.expenses.application.command.CreateExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateExpensePort;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.RequestHash;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.forecasts.application.usecase.ForecastUseCase;
import com.easyfinance.forecasts.application.response.ForecastViews;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class AlertUseCase {
    private static final ZoneId ZONE = ZoneId.of("America/Bogota");
    private final JdbcTemplate jdbc;
    private final LiquidityContext ctx;
    private final IdempotencyService idempotency;
    private final AuditEventPort audit;
    private final CreateExpensePort expenses;
    private final CreateIncomePort incomes;
    private final ForecastUseCase forecasts;
    private final PeriodResolutionService periods;
    private final BudgetExpenseExecutionQueryPort budgetExecution;

    public AlertUseCase(JdbcTemplate jdbc, LiquidityContext ctx, IdempotencyService idempotency, AuditEventPort audit,
                        CreateExpensePort expenses, CreateIncomePort incomes, ForecastUseCase forecasts, PeriodResolutionService periods, BudgetExpenseExecutionQueryPort budgetExecution) {
        this.jdbc = jdbc; this.ctx = ctx; this.idempotency = idempotency; this.audit = audit;
        this.expenses = expenses; this.incomes = incomes; this.forecasts = forecasts; this.periods = periods; this.budgetExecution = budgetExecution;
    }

    public record CreateRule(String kind, String description, BigDecimal amount, Long participantId, Long categoryId,
                             Long paymentMethodId, Long financialAccountId, String frequency, String daySpec,
                             LocalDate startOn, LocalDate endOn, String idempotencyKey) {}
    public record Preferences(boolean enabled, Integer dueDaysBefore, BigDecimal budgetThresholdPercent,
                              BigDecimal budgetThresholdAmount, String digestFrequency) {}

    @Transactional
    public AlertViews.RecurrenceRuleView createRule(long accountId, CreateRule c) {
        var actor = ctx.writer(accountId); long userId = ctx.user().userId(); String key = LiquidityContext.requireKey(c.idempotencyKey());
        validateRule(c); ctx.lockAccountShared(accountId);
        boolean admin = "ACCOUNT_ADMIN".equals(actor.membership().role().name());
        if (c.participantId() != null && !Objects.equals(c.participantId(), ctx.user().participantId()) && !admin)
            throw new com.easyfinance.shared.domain.ForbiddenOperationException("RECURRENCE_NOT_ALLOWED", "Only the owner or an account administrator may create this recurrence.");
        if (c.participantId() != null && !member(accountId, c.participantId())) throw new BusinessRuleViolationException("RECURRENCE_PARTICIPANT_INVALID", "participantId is not an active account member.");
        var claim = idempotency.claim(accountId, IdempotentOperation.CREATE_RECURRENCE, key, RequestHash.of(c), userId);
        if (claim.replay()) return rule(accountId, claim.resourceId());
        long id = jdbc.queryForObject("INSERT INTO recurrence_rules(account_id,participant_id,kind,description,amount,currency,category_id,payment_method_id,financial_account_id,frequency,day_spec,start_on,end_on,idempotency_key,request_hash,created_by,updated_by) VALUES(?,?,?,?,?,'COP',?,?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class,
                accountId,c.participantId(),c.kind(),c.description().trim(),c.amount(),c.categoryId(),c.paymentMethodId(),c.financialAccountId(),c.frequency(),c.daySpec(),c.startOn(),c.endOn(),key,RequestHash.of(c),userId,userId);
        idempotency.complete(claim, ResourceType.RECURRENCE, id);
        ctx.audit("RECURRENCE_CREATED", "RECURRENCE", id, accountId, LiquidityContext.map("kind",c.kind(),"frequency",c.frequency()), null, java.util.Map.of("state","ACTIVE"));
        return rule(accountId,id);
    }

    @Transactional(readOnly = true)
    public List<AlertViews.RecurrenceRuleView> rules(long accountId) { var actor=ctx.reader(accountId); boolean admin="ACCOUNT_ADMIN".equals(actor.membership().role().name()); return jdbc.query("SELECT id,kind,description,amount,currency,participant_id,category_id,payment_method_id,financial_account_id,frequency,day_spec,start_on,end_on,state,version FROM recurrence_rules WHERE account_id=? AND (participant_id IS NULL OR participant_id=? OR ?=TRUE) ORDER BY id DESC", (rs,n)->new AlertViews.RecurrenceRuleView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getBigDecimal(4),rs.getString(5),rs.getObject(6,Long.class),rs.getObject(7,Long.class),rs.getObject(8,Long.class),rs.getObject(9,Long.class),rs.getString(10),rs.getString(11),rs.getObject(12,LocalDate.class),rs.getObject(13,LocalDate.class),rs.getString(14),rs.getLong(15)), accountId,ctx.user().participantId(),admin); }

    @Transactional
    public List<AlertViews.AlertView> refresh(long accountId) {
        ctx.reader(accountId); ctx.lockAccountShared(accountId); List<AlertViews.AlertView> generated = refreshInternal(accountId); generated.addAll(refreshFinancialConnectors(accountId)); generated.addAll(refreshForecastAlerts(accountId));
        List<AlertViews.AlertView> result = generated.stream().filter(a -> visibleTo(accountId, a.id(), ctx.user().participantId())).map(a -> alertById(accountId, a.id(), ctx.user().participantId())).toList();
        ctx.audit("ALERTS_REFRESHED", "ACCOUNT", accountId, accountId, java.util.Map.of("generated", generated.size(), "visible", result.size()), null, java.util.Map.of("generated", generated.size(), "visible", result.size()));
        return result;
    }

    /** Distributed scheduler: the advisory lock serializes instances; it only materializes alerts/occurrences. */
    @Scheduled(fixedDelayString = "${easyfinance.ef18.scheduler.delay-ms:300000}")
    @Transactional
    public void scheduledRefresh() {
        Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_lock(?)", Boolean.class, 180018L);
        if (!Boolean.TRUE.equals(locked)) return;
        try { jdbc.query("SELECT id FROM accounts WHERE status='ACTIVE' ORDER BY id", (rs,n) -> rs.getLong(1)).forEach(accountId -> { refreshInternal(accountId); refreshFinancialConnectors(accountId); refreshForecastAlerts(accountId); }); }
        finally { jdbc.queryForObject("SELECT pg_advisory_unlock(?)", Boolean.class, 180018L); }
    }

    @Transactional(readOnly = true)
    public AlertViews.Page<AlertViews.AlertView> alerts(long accountId, String state, int page, int size) {
        var actor = ctx.reader(accountId); int p=Math.max(0,page), s=Math.min(100,Math.max(1,size));
        String filter = state == null ? "" : " AND r.state=?"; List<Object> args=new ArrayList<>(List.of(accountId,ctx.user().participantId())); if(state!=null) args.add(state); args.add(s); args.add(p*s);
        List<AlertViews.AlertView> rows=jdbc.query("SELECT a.id,a.kind,a.source_type,a.source_id,a.severity,a.basis,a.title,a.details,a.due_at,r.state,r.participant_id,a.dedup_key FROM financial_alerts a JOIN financial_alert_recipients r ON r.alert_id=a.id LEFT JOIN alert_preferences pref ON pref.account_id=r.account_id AND pref.participant_id=r.participant_id WHERE a.account_id=? AND r.participant_id=? AND COALESCE(pref.enabled,TRUE)"+filter+" ORDER BY a.id DESC LIMIT ? OFFSET ?",(rs,n)->new AlertViews.AlertView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getObject(4,Long.class),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant(),rs.getString(10),rs.getLong(11),rs.getString(12)),args.toArray());
        List<Object> countArgs = new ArrayList<>(List.of(accountId,ctx.user().participantId())); if(state!=null) countArgs.add(state); long total=jdbc.queryForObject("SELECT count(*) FROM financial_alerts a JOIN financial_alert_recipients r ON r.alert_id=a.id LEFT JOIN alert_preferences pref ON pref.account_id=r.account_id AND pref.participant_id=r.participant_id WHERE a.account_id=? AND r.participant_id=? AND COALESCE(pref.enabled,TRUE)"+filter,(rs,n)->rs.getLong(1),countArgs.toArray()); return new AlertViews.Page<>(rows,total,p,s);
    }

    @Transactional
    public void changeAlert(long accountId,long alertId,String action) { ctx.writer(accountId); ctx.lockAccountShared(accountId); if(!List.of("READ","DISMISSED","RESOLVED","SNOOZED").contains(action)) throw new BusinessRuleViolationException("ALERT_STATE_INVALID","Unsupported alert state."); int changed=jdbc.update("UPDATE financial_alert_recipients SET state=?,read_at=CASE WHEN ?='READ' THEN NOW() ELSE read_at END,dismissed_at=CASE WHEN ?='DISMISSED' THEN NOW() ELSE dismissed_at END,snoozed_until=CASE WHEN ?='SNOOZED' THEN CURRENT_DATE+7 ELSE NULL END WHERE account_id=? AND alert_id=? AND participant_id=?",action,action,action,action,accountId,alertId,ctx.user().participantId()); if(changed!=1) throw new NotFoundException("ALERT_NOT_FOUND","Alert was not found."); ctx.audit("ALERT_"+action,"ALERT",alertId,accountId,java.util.Map.of("state",action),null,java.util.Map.of("state",action)); }

    @Transactional(readOnly = true)
    public List<AlertViews.OccurrenceView> occurrences(long accountId) {
        var actor=ctx.reader(accountId); boolean admin="ACCOUNT_ADMIN".equals(actor.membership().role().name());
        return jdbc.query("SELECT o.id,o.rule_id,o.occurrence_key,o.scheduled_on,o.amount,o.state,o.linked_record_id FROM recurrence_occurrences o JOIN recurrence_rules r ON r.account_id=o.account_id AND r.id=o.rule_id WHERE o.account_id=? AND (r.participant_id IS NULL OR r.participant_id=? OR ?=TRUE) ORDER BY o.scheduled_on DESC,o.id DESC LIMIT 200",(rs,n)->new AlertViews.OccurrenceView(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getObject(4,LocalDate.class),rs.getBigDecimal(5),rs.getString(6),rs.getObject(7,Long.class)),accountId,ctx.user().participantId(),admin);
    }

    @Transactional
    public AlertViews.RecurrenceRuleView changeRuleState(long accountId,long ruleId,String state) {
        var actor=ctx.writer(accountId); boolean admin="ACCOUNT_ADMIN".equals(actor.membership().role().name()); ctx.lockAccountShared(accountId);
        Long owner=jdbc.query("SELECT participant_id FROM recurrence_rules WHERE account_id=? AND id=? FOR UPDATE",(rs,n)->rs.getObject(1,Long.class),accountId,ruleId).stream().findFirst().orElseThrow(()->new NotFoundException("RECURRENCE_NOT_FOUND","Recurrence rule was not found."));
        if(owner!=null&&!Objects.equals(owner,ctx.user().participantId())&&!admin) throw new com.easyfinance.shared.domain.ForbiddenOperationException("RECURRENCE_NOT_ALLOWED","Only the owner or an account administrator may change this recurrence.");
        if(!List.of("ACTIVE","PAUSED","CLOSED").contains(state)) throw new BusinessRuleViolationException("RECURRENCE_STATE_INVALID","Unsupported recurrence state.");
        jdbc.update("UPDATE recurrence_rules SET state=?,version=version+1,updated_by=?,updated_at=NOW() WHERE account_id=? AND id=?",state,ctx.user().userId(),accountId,ruleId);
        ctx.audit("RECURRENCE_"+state,"RECURRENCE",ruleId,accountId,java.util.Map.of("state",state),null,java.util.Map.of("state",state)); return rule(accountId,ruleId);
    }

    @Transactional
    public Long confirm(long accountId,long occurrenceId,String idempotencyKey) {
        var actor=ctx.writer(accountId); long participantId=ctx.user().participantId(); String key=LiquidityContext.requireKey(idempotencyKey); ctx.lockAccountShared(accountId);
        var row=jdbc.query("SELECT o.id,o.rule_id,o.scheduled_on,o.amount,o.state,r.kind,r.description,r.participant_id,r.category_id,r.payment_method_id,r.financial_account_id FROM recurrence_occurrences o JOIN recurrence_rules r ON r.account_id=o.account_id AND r.id=o.rule_id WHERE o.account_id=? AND o.id=? FOR UPDATE",(rs,n)->new Object[]{rs.getLong(1),rs.getLong(2),rs.getObject(3,LocalDate.class),rs.getBigDecimal(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getObject(8,Long.class),rs.getObject(9,Long.class),rs.getObject(10,Long.class),rs.getObject(11,Long.class)},accountId,occurrenceId).stream().findFirst().orElseThrow(()->new NotFoundException("OCCURRENCE_NOT_FOUND","Occurrence was not found."));
        String kind=(String)row[5]; Long participant=(Long)row[7]; boolean admin="ACCOUNT_ADMIN".equals(actor.membership().role().name()); if(participant!=null&&!Objects.equals(participant,participantId)&&!admin) throw new com.easyfinance.shared.domain.ForbiddenOperationException("RECURRENCE_NOT_ALLOWED","The recurrence belongs to another participant.");
        if ("CONFIRMED_EXTERNALLY".equals(row[4])) {
            Long linked = (Long) jdbc.queryForObject("SELECT linked_record_id FROM recurrence_occurrences WHERE account_id=? AND id=?", Long.class, accountId, occurrenceId);
            if (linked == null) throw new BusinessRuleViolationException("OCCURRENCE_LINK_INVALID", "The confirmed occurrence has no linked movement.");
            return linked;
        }
        if("SKIPPED".equals(row[4])||"CANCELLED".equals(row[4])) throw new BusinessRuleViolationException("OCCURRENCE_NOT_ACTIVE","The occurrence is not available for confirmation.");
        try { RequestIdempotencyContext.set(key); Long id; if("INCOME".equals(kind)) id=incomes.createIncome(new CreateIncomeCommand(accountId,participant==null?participantId:participant,(Long)row[8],(String)row[6],com.easyfinance.shared.domain.Money.cop((BigDecimal)row[3]),(LocalDate)row[2],(Long)row[10])).id(); else id=expenses.createExpense(new CreateExpenseCommand(accountId,participant==null?participantId:participant,(Long)row[8],(Long)row[9],(String)row[6],com.easyfinance.shared.domain.Money.cop((BigDecimal)row[3]),(LocalDate)row[2],ExpensePaymentState.PENDING)).id(); jdbc.update("UPDATE recurrence_occurrences SET state='CONFIRMED_EXTERNALLY',linked_record_type=?,linked_record_id=?,updated_at=NOW() WHERE account_id=? AND id=?",kind,id,accountId,occurrenceId); ctx.audit("RECURRENCE_CONFIRMED","OCCURRENCE",occurrenceId,accountId,java.util.Map.of("movementId",id,"kind",kind),java.util.Map.of("state",row[4]),java.util.Map.of("state","CONFIRMED_EXTERNALLY")); return id; } finally { RequestIdempotencyContext.clear(); }
    }

    @Transactional(readOnly = true)
    public AlertViews.AlertPreferencesView preferences(long accountId) { ctx.reader(accountId); return jdbc.query("SELECT enabled,due_days_before,budget_threshold_percent,budget_threshold_amount,digest_frequency FROM alert_preferences WHERE account_id=? AND participant_id=?",(rs,n)->new AlertViews.AlertPreferencesView(rs.getBoolean(1),rs.getInt(2),rs.getBigDecimal(3),rs.getBigDecimal(4),rs.getString(5)),accountId,ctx.user().participantId()).stream().findFirst().orElse(new AlertViews.AlertPreferencesView(true,3,null,null,"NONE")); }
    @Transactional public AlertViews.AlertPreferencesView savePreferences(long accountId, Preferences p) { var a=ctx.writer(accountId); long userId=ctx.user().userId(); long participantId=ctx.user().participantId(); int days=p.dueDaysBefore()==null?3:p.dueDaysBefore(); if(days<0||days>60) throw new BusinessRuleViolationException("ALERT_PREFERENCES_INVALID","dueDaysBefore must be between 0 and 60."); jdbc.update("INSERT INTO alert_preferences(account_id,participant_id,enabled,due_days_before,budget_threshold_percent,budget_threshold_amount,digest_frequency,updated_by) VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(account_id,participant_id) DO UPDATE SET enabled=EXCLUDED.enabled,due_days_before=EXCLUDED.due_days_before,budget_threshold_percent=EXCLUDED.budget_threshold_percent,budget_threshold_amount=EXCLUDED.budget_threshold_amount,digest_frequency=EXCLUDED.digest_frequency,updated_by=EXCLUDED.updated_by,updated_at=NOW()",accountId,participantId,p.enabled(),days,p.budgetThresholdPercent(),p.budgetThresholdAmount(),p.digestFrequency()==null?"NONE":p.digestFrequency(),userId); ctx.audit("ALERT_PREFERENCES_UPDATED","ALERT_PREFERENCES",participantId,accountId,null,null,java.util.Map.of("enabled",p.enabled())); return preferences(accountId); }

    private List<AlertViews.AlertView> refreshInternalLegacy(long accountId) { LocalDate today=LocalDate.now(ZONE); List<AlertViews.AlertView> out=new ArrayList<>(); jdbc.query("SELECT rr.id,rr.participant_id,rr.kind,rr.description,rr.amount,rr.frequency,rr.day_spec,rr.start_on,rr.end_on,rr.state FROM recurrence_rules rr WHERE rr.account_id=? AND rr.state='ACTIVE'",rs->{ long rule=rs.getLong(1); Long owner=rs.getObject(2,Long.class); String kind=rs.getString(3),desc=rs.getString(4),freq=rs.getString(6); LocalDate from=rs.getObject(8,LocalDate.class),end=rs.getObject(9,LocalDate.class); for(LocalDate d=from;!d.isAfter(today.plusDays(90))&&(end==null||!d.isAfter(end));d=next(d,freq)){ String key=d.toString(); long occ=jdbc.queryForObject("INSERT INTO recurrence_occurrences(account_id,rule_id,occurrence_key,scheduled_on,amount,source_hash) VALUES(?,?,?,?,?,?) ON CONFLICT(account_id,rule_id,occurrence_key) DO UPDATE SET amount=EXCLUDED.amount RETURNING id",Long.class,accountId,rule,key,d,rs.getBigDecimal(5),RequestHash.of(List.of(rule,key,rs.getBigDecimal(5)))); long aid=jdbc.queryForObject("INSERT INTO financial_alerts(account_id,kind,source_type,source_id,occurrence_key,severity,basis,title,details,dedup_key,content_hash) VALUES(?,?,?,?,?,'INFO','ESTIMATED',?,?,?,?) ON CONFLICT(account_id,dedup_key) DO UPDATE SET details=EXCLUDED.details RETURNING id",Long.class,accountId,"RECURRING_"+kind,occ,key,"INCOME".equalsIgnoreCase(kind)?"Ingreso previsto":"Gasto previsto",desc,"RECURRENCE:"+rule+":"+key,RequestHash.of(List.of(rule,key,desc))); jdbc.update("INSERT INTO financial_alert_recipients(alert_id,account_id,participant_id) SELECT ?,account_id,participant_id FROM account_participants WHERE account_id=? AND status='ACTIVE' AND (? IS NULL OR participant_id=?) ON CONFLICT DO NOTHING",aid,accountId,owner,owner); out.add(alertById(accountId,aid)); } }); return out; }
    private List<AlertViews.AlertView> refreshInternal(long accountId) {
        LocalDate today = LocalDate.now(ZONE); List<AlertViews.AlertView> out = new ArrayList<>();
        jdbc.queryForList("SELECT id,participant_id,kind,description,amount,frequency,day_spec,start_on,end_on FROM recurrence_rules WHERE account_id=? AND \"state\"='ACTIVE'", accountId).forEach(row -> {
            long rule = ((Number) row.get("id")).longValue(); Long owner = (Long) row.get("participant_id"); String kind = (String) row.get("kind"); String desc = (String) row.get("description"); String freq = (String) row.get("frequency"); BigDecimal amount = (BigDecimal) row.get("amount"); LocalDate from = ((java.sql.Date) row.get("start_on")).toLocalDate(); java.sql.Date endSql = (java.sql.Date) row.get("end_on"); LocalDate end = endSql == null ? null : endSql.toLocalDate();
            String daySpec = (String) row.get("day_spec");
            for (LocalDate d : occurrenceDates(accountId, from, today.plusDays(90), end, freq, daySpec)) {
                String key = d.toString(); long occ = jdbc.queryForObject("INSERT INTO recurrence_occurrences(account_id,rule_id,occurrence_key,scheduled_on,amount,source_hash) VALUES(?,?,?,?,?,?) ON CONFLICT(account_id,rule_id,occurrence_key) DO UPDATE SET amount=EXCLUDED.amount RETURNING id", Long.class, accountId, rule, key, d, amount, RequestHash.of(List.of(rule,key,amount)));
                long aid = jdbc.queryForObject("INSERT INTO financial_alerts(account_id,kind,source_type,source_id,occurrence_key,severity,basis,title,details,dedup_key,content_hash) VALUES(?,?,?,?,?,'INFO','ESTIMATED',?,?,?,?) ON CONFLICT(account_id,dedup_key) DO UPDATE SET details=EXCLUDED.details RETURNING id", Long.class, accountId, "RECURRING_"+kind, "RECURRENCE", occ, key, "INCOME".equals(kind) ? "Ingreso previsto" : "Gasto previsto", desc, "RECURRENCE:"+rule+":"+key, RequestHash.of(List.of(rule,key,desc)));
                addRecipients(aid, accountId, owner); out.add(alertById(accountId, aid));
            }
        }); return out;
    }
    private List<AlertViews.AlertView> refreshForecastAlerts(long accountId) {
        List<AlertViews.AlertView> out = new ArrayList<>();
        try {
            ForecastViews.ForecastView forecast = forecasts.forecastForSystem(accountId, "BASE", 3, PeriodType.FINANCIAL_CYCLE, null, null, null, null, null, null);
            for (ForecastViews.ForecastPeriod period : forecast.periods()) {
                BigDecimal deficit = period.estimated().liquidityDeficit().value();
                if (deficit == null || deficit.signum() <= 0) continue;
                String key = "FORECAST:BASE:3:" + period.label(); String hash = RequestHash.of(List.of(period.label(), deficit, period.warnings()));
                Long id = jdbc.queryForObject("INSERT INTO financial_alerts(account_id,kind,source_type,source_id,occurrence_key,severity,basis,title,details,dedup_key,content_hash) VALUES(?,?,?,NULL,?,'WARNING','ESTIMATED',?,?,?,?) ON CONFLICT(account_id,dedup_key) DO UPDATE SET details=EXCLUDED.details,content_hash=EXCLUDED.content_hash RETURNING id", Long.class, accountId, "FORECAST_DEFICIT", "FORECAST", period.label(), "Déficit de liquidez proyectado", "EF-17 BASE: " + deficit + " COP; no se crea ningún movimiento.", key, hash);
                jdbc.update("INSERT INTO financial_alert_recipients(alert_id,account_id,participant_id) SELECT ?,account_id,participant_id FROM account_participants WHERE account_id=? AND status='ACTIVE' ON CONFLICT DO NOTHING", id, accountId);
                out.add(alertById(accountId, id));
            }
        } catch (RuntimeException ignored) {
            // A missing opening balance or unavailable source remains an EF-17 warning, not a fabricated alert amount.
        }
        return out;
    }
    private List<AlertViews.AlertView> refreshFinancialConnectors(long accountId) {
        List<AlertViews.AlertView> out = new ArrayList<>();
        int days = jdbc.queryForList("SELECT COALESCE(MIN(due_days_before),3) AS days FROM alert_preferences WHERE account_id=? AND enabled", accountId).stream().findFirst().map(r -> ((Number) r.get("days")).intValue()).orElse(3);
        jdbc.query("SELECT id,participant_id,name,remaining_amount,end_date FROM debts WHERE account_id=? AND state='ACTIVE' AND remaining_amount>0 AND end_date IS NOT NULL AND end_date BETWEEN CURRENT_DATE AND CURRENT_DATE + (? * INTERVAL '1 day')", (rs,n) -> { out.add(upsertConnectorAlert(accountId,"DEBT_DUE","DEBT",rs.getLong("id"),rs.getObject("end_date",LocalDate.class),"WARNING","CONFIRMED","Vencimiento de deuda",rs.getString("name")+" · saldo pendiente "+rs.getBigDecimal("remaining_amount")+" COP","DEBT:"+rs.getLong("id")+":"+rs.getObject("end_date",LocalDate.class),List.of(rs.getLong("id"),rs.getBigDecimal("remaining_amount")),rs.getObject("participant_id",Long.class))); return null; }, accountId, days);
        jdbc.query("SELECT id,financial_account_id,due_date,COALESCE(payment_total,statement_total) AS amount,minimum_payment FROM card_statements WHERE account_id=? AND status='ACTIVE' AND due_date IS NOT NULL AND due_date BETWEEN CURRENT_DATE AND CURRENT_DATE + (? * INTERVAL '1 day')", (rs,n) -> { BigDecimal amount=rs.getBigDecimal("amount"); String basis=amount==null?"UNKNOWN":"CONFIRMED"; out.add(upsertConnectorAlert(accountId,"CARD_DUE","CARD_STATEMENT",rs.getLong("id"),rs.getObject("due_date",LocalDate.class),"WARNING",basis,"Vencimiento de tarjeta","Pago declarado de tarjeta"+(amount==null?" con importe desconocido":" por "+amount+" COP"),"CARD:"+rs.getLong("id")+":"+rs.getObject("due_date",LocalDate.class),List.of(rs.getLong("id"),amount),null)); return null; }, accountId, days);
        jdbc.query("SELECT id,financial_account_id,cut_date FROM card_statements WHERE account_id=? AND status='ACTIVE' AND cut_date BETWEEN CURRENT_DATE AND CURRENT_DATE + (? * INTERVAL '1 day')", (rs,n) -> { LocalDate cut=rs.getObject("cut_date",LocalDate.class); out.add(upsertConnectorAlert(accountId,"CARD_CUT","CARD_STATEMENT",rs.getLong("id"),cut,"INFO","CONFIRMED","Corte de tarjeta","Se acerca el corte de la tarjeta","CARD_CUT:"+rs.getLong("id")+":"+cut,List.of(rs.getLong("id"),cut),null)); return null; }, accountId, days);
        jdbc.query("SELECT id,owner_participant_id,name,principal_outstanding FROM receivables WHERE account_id=? AND state='ACTIVE' AND principal_outstanding>0", (rs,n) -> { out.add(upsertConnectorAlert(accountId,"RECEIVABLE_OUTSTANDING","RECEIVABLE",rs.getLong("id"),null,"INFO","UNKNOWN","Cuenta por cobrar pendiente",rs.getString("name")+" · capital pendiente "+rs.getBigDecimal("principal_outstanding")+" COP; fecha de cobro no conocida","RECEIVABLE:"+rs.getLong("id")+":OUTSTANDING",List.of(rs.getLong("id"),rs.getBigDecimal("principal_outstanding")),rs.getLong("owner_participant_id"))); return null; }, accountId);
        BigDecimal threshold = jdbc.queryForList("SELECT COALESCE(MAX(budget_threshold_percent),100) AS threshold FROM alert_preferences WHERE account_id=? AND enabled", accountId).stream().findFirst().map(r -> (BigDecimal) r.get("threshold")).orElse(new BigDecimal("100"));
        ResolvedPeriod currentPeriod = periods.operative(accountId).resolveDate(ctx.today());
        effectiveBudgetAlerts(accountId, currentPeriod, threshold, out);
        jdbc.query("SELECT p.id,p.name,s.current_budget,s.executed,s.committed,s.overspent FROM projects p JOIN v_project_budget_status s ON s.account_id=p.account_id AND s.project_id=p.id WHERE p.account_id=? AND p.state IN ('ACTIVE','ON_HOLD') AND (s.overspent>0 OR (s.current_budget>0 AND (s.executed+s.committed)>=s.current_budget))", (rs,n) -> { BigDecimal overspent=rs.getBigDecimal("overspent"); out.add(upsertConnectorAlert(accountId,"PROJECT_THRESHOLD","PROJECT",rs.getLong("id"),null,"WARNING","CONFIRMED","Desviación de proyecto",rs.getString("name")+" · " +(overspent.signum()>0?"exceso "+overspent:"presupuesto comprometido"),"PROJECT:"+rs.getLong("id")+":"+LocalDate.now(ZONE),List.of(rs.getLong("id"),rs.getBigDecimal("executed"),rs.getBigDecimal("committed"),overspent),null)); return null; }, accountId);
        jdbc.query("SELECT g.goal_id,g.fund_id,f.owner_participant_id,f.name,f.target_amount,f.target_date,g.balance,g.shortfall FROM v_savings_goal_status g JOIN funds f ON f.account_id=g.account_id AND f.id=g.fund_id WHERE g.account_id=? AND g.goal_state='ACTIVE' AND f.state='ACTIVE' AND g.shortfall>0 AND f.target_date IS NOT NULL AND f.target_date<=CURRENT_DATE + (? * INTERVAL '1 day')", (rs,n) -> { out.add(upsertConnectorAlert(accountId,"GOAL_CONTRIBUTION","SAVINGS_GOAL",rs.getLong("goal_id"),rs.getObject("target_date",LocalDate.class),"INFO","CONFIRMED","Aporte de meta pendiente",rs.getString("name")+" · faltan "+rs.getBigDecimal("shortfall")+" COP","GOAL:"+rs.getLong("goal_id")+":"+rs.getObject("target_date",LocalDate.class),List.of(rs.getLong("goal_id"),rs.getBigDecimal("balance"),rs.getBigDecimal("shortfall")),rs.getObject("owner_participant_id",Long.class))); return null; }, accountId, days);
        jdbc.query("SELECT id,owner_participant_id,name,target_amount,target_date FROM funds WHERE account_id=? AND state='ACTIVE' AND target_date IS NOT NULL AND target_date<=CURRENT_DATE + (? * INTERVAL '1 day') AND NOT EXISTS (SELECT 1 FROM fund_goal_profiles g WHERE g.account_id=funds.account_id AND g.fund_id=funds.id)", (rs,n) -> { out.add(upsertConnectorAlert(accountId,"FUND_CONTRIBUTION","FUND",rs.getLong("id"),rs.getObject("target_date",LocalDate.class),"INFO","ESTIMATED","Aporte de fondo pendiente",rs.getString("name")+" · objetivo "+rs.getBigDecimal("target_amount")+" COP","FUND:"+rs.getLong("id")+":"+rs.getObject("target_date",LocalDate.class),List.of(rs.getLong("id"),rs.getBigDecimal("target_amount")),rs.getObject("owner_participant_id",Long.class))); return null; }, accountId, days);
        return out;
    }
    private void effectiveBudgetAlerts(long accountId, ResolvedPeriod period, BigDecimal threshold, List<AlertViews.AlertView> out) {
        record Line(long id, Long categoryId, CategoryBudgetScope scope, Long participantId, BigDecimal planned, String name) {}
        record GroupKey(Long categoryId, CategoryBudgetScope scope, Long participantId) {}
        List<Line> lines = jdbc.query("SELECT sb.id,sb.category_id,sb.category_scope,sb.participant_id,sb.planned_amount,sb.name FROM sub_budgets sb JOIN budgets b ON b.account_id=sb.account_id AND b.id=sb.budget_id WHERE sb.account_id=? AND b.period_start=? AND b.period_end=? AND sb.status='ACTIVE' AND b.status='ACTIVE' AND sb.planned_amount>0", (rs,n) -> new Line(rs.getLong("id"),rs.getObject("category_id",Long.class),CategoryBudgetScope.valueOf(rs.getString("category_scope")),rs.getObject("participant_id",Long.class),rs.getBigDecimal("planned_amount"),rs.getString("name")), accountId, period.start(), period.end());
        List<Line> manual=lines.stream().filter(l -> l.categoryId()!=null).toList(); if(manual.isEmpty()) return;
        Map<Long,BigDecimal> executed=new HashMap<>();
        manual.stream().collect(java.util.stream.Collectors.groupingBy(l->new GroupKey(l.categoryId(),l.scope(),l.participantId()))).forEach((key,group)->{
            BigDecimal effective;
            if (key.participantId()==null) {
                effective=budgetExecution.sumManualExecutionByCategoryScope(accountId,period.start(),period.end(),List.of(new BudgetExpenseExecutionQueryPort.CategoryScopeKey(key.categoryId(),key.scope()))).getOrDefault(key.categoryId(),BigDecimal.ZERO);
            } else {
                effective=budgetExecution.sumManualExecutionByCategoryParticipantScope(accountId,period.start(),period.end(),List.of(new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(key.categoryId(),key.participantId(),key.scope()))).getOrDefault(new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(key.categoryId(),key.participantId()),BigDecimal.ZERO);
            }
            BigDecimal total=group.stream().map(Line::planned).reduce(BigDecimal.ZERO,BigDecimal::add); BigDecimal used=BigDecimal.ZERO;
            for(int i=0;i<group.size();i++){Line l=group.get(i); BigDecimal share=i==group.size()-1?effective.subtract(used):effective.multiply(l.planned()).divide(total,2,java.math.RoundingMode.HALF_UP); executed.put(l.id(),share); used=used.add(share);}
        });
        for(Line l:manual){BigDecimal value=executed.getOrDefault(l.id(),BigDecimal.ZERO); if(value.compareTo(l.planned().multiply(threshold).divide(new BigDecimal("100"),2,java.math.RoundingMode.HALF_UP))>=0){String key="BUDGET:"+l.id()+":"+period.start()+":"+period.end(); out.add(upsertConnectorAlert(accountId,"BUDGET_THRESHOLD","BUDGET",l.id(),null,"WARNING","CONFIRMED","Umbral presupuestario alcanzado",l.name()+" · ejecutado "+value+" de "+l.planned()+" COP",key,List.of(l.id(),value,l.planned(),threshold,period.start(),period.end()),null));}}
    }
    private AlertViews.AlertView upsertConnectorAlert(long accountId,String kind,String sourceType,Long sourceId,LocalDate dueDate,String severity,String basis,String title,String details,String dedupKey,Object hashSource,Long owner) {
        java.sql.Timestamp dueAt=dueDate==null?null:java.sql.Timestamp.valueOf(dueDate.atStartOfDay()); String hash=RequestHash.of(hashSource);
        long id=jdbc.queryForObject("INSERT INTO financial_alerts(account_id,kind,source_type,source_id,severity,basis,title,details,due_at,dedup_key,content_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(account_id,dedup_key) DO UPDATE SET severity=EXCLUDED.severity,basis=EXCLUDED.basis,title=EXCLUDED.title,details=EXCLUDED.details,due_at=EXCLUDED.due_at,content_hash=EXCLUDED.content_hash RETURNING id",Long.class,accountId,kind,sourceType,sourceId,severity,basis,title,details,dueAt,dedupKey,hash);
        jdbc.update("INSERT INTO financial_alert_recipients(alert_id,account_id,participant_id) SELECT ?,account_id,participant_id FROM account_participants WHERE account_id=? AND status='ACTIVE' AND (?::bigint IS NULL OR participant_id=?) ON CONFLICT DO NOTHING",id,accountId,owner,owner);
        return alertById(accountId,id);
    }
    private List<LocalDate> occurrenceDates(long accountId, LocalDate from, LocalDate horizon, LocalDate end, String frequency, String daySpec) {
        List<LocalDate> dates=new ArrayList<>(); LocalDate limit=end==null?horizon:end.isBefore(horizon)?end:horizon;
        if ("CYCLE".equals(frequency)) {
            var resolver=periods.operative(accountId); for (ResolvedPeriod p:resolver.covering(from,limit)) { LocalDate d=daySpecValue(p,daySpec); if(!d.isBefore(from)&&!d.isAfter(limit)) dates.add(d); } return dates;
        }
        LocalDate d=from; while(!d.isAfter(limit)){ LocalDate adjusted=daySpecValue(d,daySpec); if(!adjusted.isBefore(from)&&!adjusted.isAfter(limit)) dates.add(adjusted); d=next(d,frequency); } return dates.stream().distinct().toList();
    }
    private LocalDate daySpecValue(ResolvedPeriod p,String spec){ if("CYCLE_END".equalsIgnoreCase(spec)||"END".equalsIgnoreCase(spec)) return p.end(); if("CYCLE_START".equalsIgnoreCase(spec)||"START".equalsIgnoreCase(spec)) return p.start(); return daySpecValue(p.start(),spec); }
    private LocalDate daySpecValue(LocalDate basis,String spec){ try { if(spec!=null&&spec.toUpperCase().startsWith("DAY_")){ int day=Integer.parseInt(spec.substring(4)); return basis.withDayOfMonth(Math.min(day,basis.lengthOfMonth())); } } catch(NumberFormatException ignored){} return basis; }
    private LocalDate next(LocalDate d,String f){return switch(f){case"WEEKLY"->d.plusWeeks(1);case"BIWEEKLY"->d.plusWeeks(2);case"QUARTERLY"->d.plusMonths(3);case"YEARLY"->d.plusYears(1);default->d.plusMonths(1);};}
    private void addRecipients(long alertId,long accountId,Long owner){ jdbc.update("INSERT INTO financial_alert_recipients(alert_id,account_id,participant_id) SELECT ?,ap.account_id,ap.participant_id FROM account_participants ap LEFT JOIN alert_preferences pref ON pref.account_id=ap.account_id AND pref.participant_id=ap.participant_id WHERE ap.account_id=? AND ap.status='ACTIVE' AND COALESCE(pref.enabled,TRUE) AND (?::bigint IS NULL OR ap.participant_id=? OR ap.role='ACCOUNT_ADMIN') ON CONFLICT DO NOTHING",alertId,accountId,owner,owner); }
    private boolean visibleTo(long accountId,long alertId,long participantId){ return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM financial_alert_recipients r LEFT JOIN alert_preferences p ON p.account_id=r.account_id AND p.participant_id=r.participant_id WHERE r.account_id=? AND r.alert_id=? AND r.participant_id=? AND COALESCE(p.enabled,TRUE))",Boolean.class,accountId,alertId,participantId)); }
    private AlertViews.AlertView alertById(long accountId,long id){return alertById(accountId,id,null);}
    private AlertViews.AlertView alertById(long accountId,long id,Long participantId){String recipient=participantId==null?"":" AND r.participant_id=?"; List<Object> args=new ArrayList<>(List.of(accountId,id)); if(participantId!=null) args.add(participantId); return jdbc.query("SELECT a.id,a.kind,a.source_type,a.source_id,a.severity,a.basis,a.title,a.details,a.due_at,r.state,r.participant_id,a.dedup_key FROM financial_alerts a JOIN financial_alert_recipients r ON r.alert_id=a.id WHERE a.account_id=? AND a.id=?"+recipient+" ORDER BY r.participant_id LIMIT 1",(rs,n)->new AlertViews.AlertView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getObject(4,Long.class),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant(),rs.getString(10),rs.getLong(11),rs.getString(12)),args.toArray()).stream().findFirst().orElseThrow();}
    private AlertViews.RecurrenceRuleView rule(long accountId,long id){return jdbc.query("SELECT id,kind,description,amount,currency,participant_id,category_id,payment_method_id,financial_account_id,frequency,day_spec,start_on,end_on,state,version FROM recurrence_rules WHERE account_id=? AND id=?",(rs,n)->new AlertViews.RecurrenceRuleView(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getBigDecimal(4),rs.getString(5),rs.getObject(6,Long.class),rs.getObject(7,Long.class),rs.getObject(8,Long.class),rs.getObject(9,Long.class),rs.getString(10),rs.getString(11),rs.getObject(12,LocalDate.class),rs.getObject(13,LocalDate.class),rs.getString(14),rs.getLong(15)),accountId,id).stream().findFirst().orElseThrow(()->new NotFoundException("RECURRENCE_NOT_FOUND","Recurrence rule was not found."));}
    private boolean member(long a,long p){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM account_participants WHERE account_id=? AND participant_id=? AND status='ACTIVE')",Boolean.class,a,p));}
    private static void validateRule(CreateRule c){if(c.kind()==null||!List.of("INCOME","EXPENSE").contains(c.kind()))throw new BusinessRuleViolationException("RECURRENCE_KIND_INVALID","kind must be INCOME or EXPENSE.");if(c.description()==null||c.description().isBlank()||c.description().length()>200)throw new BusinessRuleViolationException("RECURRENCE_DESCRIPTION_INVALID","description is required and has a maximum of 200 characters.");if(c.amount()==null||c.amount().signum()<=0)throw new BusinessRuleViolationException("RECURRENCE_AMOUNT_INVALID","amount must be positive.");if(c.frequency()==null||!List.of("CYCLE","WEEKLY","BIWEEKLY","MONTHLY","QUARTERLY","YEARLY").contains(c.frequency()))throw new BusinessRuleViolationException("RECURRENCE_FREQUENCY_INVALID","frequency is invalid.");if(c.startOn()==null||c.daySpec()==null||c.daySpec().isBlank())throw new BusinessRuleViolationException("RECURRENCE_SCHEDULE_INVALID","startOn and daySpec are required.");}
}
