package com.easyfinance.debts.application.usecase;

import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.RegisterDebtPaymentResponse;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-15: the historical debt-payment writer uses the same transactional claim semantics as newer modules. */
class Ef15HistoricalWritersIdempotencyIT extends InterestOnlyITSupport {
    @AfterEach
    void clearKey() { RequestIdempotencyContext.clear(); }

    @Test
    void sameKeyReplaysAndDifferentContentConflictsWithoutSecondPayment() {
        Fx fx = fixture();
        DebtResponse debt = createScheduled(fx, "1000000", 1, "1000000");
        String key = "ef15-payment-replay-01";
        RegisterDebtPaymentResponse first = register(fx, debt.id(), "600000", key);
        RegisterDebtPaymentResponse replay = register(fx, debt.id(), "600000", key);
        assertThat(replay.payment().id()).isEqualTo(first.payment().id());
        assertThat(count("debt_payments WHERE debt_id = " + debt.id() + " AND status = 'ACTIVE'")).isEqualTo(1);
        assertThatThrownBy(() -> register(fx, debt.id(), "700000", key))
                .hasMessageContaining("idempotency");
    }

    @Test
    void concurrentIdenticalRequestsCreateOnePayment() throws Exception {
        Fx fx = fixture();
        DebtResponse debt = createScheduled(fx, "5000000", 1, "5000000");
        String key = "ef15-payment-race-01";
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) calls.add(() -> register(fx, debt.id(), "1000000", key));
        List<Object> results = raceAll(calls);
        assertThat(results).allMatch(RegisterDebtPaymentResponse.class::isInstance);
        assertThat(results.stream().map(r -> ((RegisterDebtPaymentResponse) r).payment().id()).distinct()).hasSize(1);
        assertThat(count("debt_payments WHERE debt_id = " + debt.id() + " AND status = 'ACTIVE'")).isEqualTo(1);
    }

    @Test
    void auditFailureRollsBackPaymentAndClaimAndAuditEventsAreImmutable() {
        Fx fx = fixture();
        DebtResponse debt = createScheduled(fx, "1000000", 1, "1000000");
        auditPort.fail.set(true);
        assertThatThrownBy(() -> register(fx, debt.id(), "500000", "ef15-payment-rollback-01"))
                .isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(count("debt_payments WHERE debt_id = " + debt.id() + " AND status = 'ACTIVE'")).isZero();
        register(fx, debt.id(), "500000", "ef15-payment-rollback-01");
        Long eventId = jdbc.queryForObject("SELECT id FROM audit_events WHERE event_type = 'DEBT_PAYMENT_REGISTERED' AND aggregate_id = (SELECT MAX(id) FROM debt_payments WHERE debt_id = ?)", Long.class, debt.id());
        assertThatThrownBy(() -> jdbc.update("UPDATE audit_events SET event_type = 'TAMPERED' WHERE id = ?", eventId))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    private RegisterDebtPaymentResponse register(Fx fx, long debtId, String amount, String key) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(key);
        return registerPaymentPort.registerDebtPayment(new RegisterDebtPaymentCommand(fx.accountId(), debtId,
                DebtPaymentType.INSTALLMENT, cop(amount), cop("0"), LocalDate.of(2026, 6, 1), "EF15", false, null, null, null));
    }
}
