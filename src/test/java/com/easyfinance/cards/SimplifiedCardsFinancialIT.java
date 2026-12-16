package com.easyfinance.cards;

import com.easyfinance.cards.application.usecase.SimpleCardQueryUseCase;
import com.easyfinance.periods.PeriodsITSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** Financial rules for the simplified card read model, backed by PostgreSQL. */
class SimplifiedCardsFinancialIT extends PeriodsITSupport {
    @Autowired SimpleCardQueryUseCase cards;

    @Test
    void includesPriorAndCurrentUnpaidInstallmentsAndReservesOnlyTheNextObligation() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long category = category(fx.accountId(), "EXPENSE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods(account_id,name,normalized_name,type,status) VALUES(?,?,'amex-test','CREDIT_CARD','ACTIVE') RETURNING id", Long.class, fx.accountId(), "American Express Platinum");
        long fa = jdbc.queryForObject("INSERT INTO financial_accounts(account_id,name,normalized_name,kind,owner_participant_id,status) VALUES(?,?,'amex-fa-test','CREDIT_CARD',?,'ACTIVE') RETURNING id", Long.class, fx.accountId(), "American Express Platinum", fx.admin());
        jdbc.update("INSERT INTO payment_method_account_links(account_id,payment_method_id,financial_account_id,effective_from,status) VALUES(?,?,?,'2025-01-01','ACTIVE')", fx.accountId(), pm, fa);
        jdbc.update("INSERT INTO card_terms(account_id,financial_account_id,payment_method_id,effective_from,credit_limit,cut_rule,cut_day,due_rule,due_day,source,idempotency_key,request_hash) VALUES(?,?,?,'2026-12-01',10000000,'FIXED_DAY',15,'FIXED_DAY',2,'DECLARED','simple-financial-it-001','hash')", fx.accountId(), fa, pm);
        long expense = jdbc.queryForObject("INSERT INTO expenses(account_id,category_id,payment_method_id,participant_id,description,amount,currency,expense_date,payment_state,status,expense_type) VALUES(?,?,?,?,'Compra cuotas',3000,'COP','2026-10-15','IN_POCKET','ACTIVE','INSTALLMENT') RETURNING id", Long.class, fx.accountId(), category, pm, fx.admin());
        long debt = jdbc.queryForObject("INSERT INTO debts(account_id,participant_id,origin_expense_id,source_type,name,total_amount,scheduled_total_amount,total_currency,remaining_amount,remaining_currency,installment_count,installment_amount,installment_currency,start_date,state) VALUES(?,?,?,'INSTALLMENT_EXPENSE','Compra cuotas',3000,3000,'COP',2000,'COP',3,1000,'COP','2026-10-15','ACTIVE') RETURNING id", Long.class, fx.accountId(), fx.admin(), expense);
        jdbc.update("INSERT INTO debt_payments(account_id,debt_id,participant_id,payment_type,amount,capital_amount,interest_amount,currency,payment_date,status) VALUES(?,?,?,'INSTALLMENT',600,600,0,'COP','2026-10-01','ACTIVE')", fx.accountId(), debt, fx.admin());
        jdbc.update("INSERT INTO debt_payments(account_id,debt_id,participant_id,payment_type,amount,capital_amount,interest_amount,currency,payment_date,status) VALUES(?,?,?,'INSTALLMENT',400,400,0,'COP','2026-12-20','ACTIVE')", fx.accountId(), debt, fx.admin());
        jdbc.update("INSERT INTO debt_payments(account_id,debt_id,participant_id,payment_type,amount,capital_amount,interest_amount,currency,payment_date,status) VALUES(?,?,?,'INSTALLMENT',500,500,0,'COP','2026-12-20','ACTIVE')", fx.accountId(), debt, fx.admin());

        var card = cards.overview(fx.accountId(), LocalDate.of(2026, 12, 20)).cards().getFirst();
        assertThat(card.nextPayment()).isEqualByComparingTo("500");
        assertThat(card.nextPaymentDate()).isEqualTo(LocalDate.of(2027, 1, 2));
        assertThat(card.openCyclePayment()).isEqualByComparingTo("1000");
        assertThat(card.reserved()).isEqualByComparingTo("500");
        assertThat(card.debtTotal()).isEqualByComparingTo("2000");
        assertThat(card.paymentDate()).isEqualTo(LocalDate.of(2027, 2, 2));
    }

    @Test
    void unconfiguredCardReturnsUnknownPaymentInsteadOfZero() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        jdbc.update("INSERT INTO payment_methods(account_id,name,normalized_name,type,status) VALUES(?,?,'unconfigured-card','CREDIT_CARD','ACTIVE')", fx.accountId(), "Sin configurar");
        var card = cards.overview(fx.accountId(), LocalDate.of(2026, 12, 20)).cards().stream().filter(c -> c.name().equals("Sin configurar")).findFirst().orElseThrow();
        assertThat(card.nextPayment()).isNull();
        assertThat(card.paymentDate()).isNull();
    }

    @Test
    void repeatedSameDayConfigurationUsesTheRealServiceAndPreservesAtoBtoAHistory() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long pm = jdbc.queryForObject("INSERT INTO payment_methods(account_id,name,normalized_name,type,status) VALUES(?,?,'service-config-card','CREDIT_CARD','ACTIVE') RETURNING id", Long.class, fx.accountId(), "Servicio configuración");
        cards.configure(fx.accountId(), pm, new BigDecimal("1000"), 15, 2);
        cards.configure(fx.accountId(), pm, new BigDecimal("2000"), 15, 2);
        cards.configure(fx.accountId(), pm, new BigDecimal("1000"), 15, 2);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM card_terms WHERE account_id=? AND payment_method_id=?", Integer.class, fx.accountId(), pm)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM card_terms WHERE account_id=? AND payment_method_id=? AND status='ACTIVE' AND effective_to IS NULL", Integer.class, fx.accountId(), pm)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT credit_limit FROM card_terms WHERE account_id=? AND payment_method_id=? AND status='ACTIVE'", BigDecimal.class, fx.accountId(), pm)).isEqualByComparingTo("1000");
    }
}
