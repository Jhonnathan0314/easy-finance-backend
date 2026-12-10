package com.easyfinance.debts.application.usecase;

import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.query.ListDebtsQuery;
import com.easyfinance.debts.application.response.DebtCapitalMovementResponse;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.InterestProjectionResponse;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-05: INTEREST_ONLY debts and capital movements against a real PostgreSQL (synthetic data only). */
class DebtInterestOnlyIT extends InterestOnlyITSupport {

    private static final LocalDate D1 = LocalDate.of(2026, 3, 1);
    private static final LocalDate D2 = LocalDate.of(2026, 4, 1);

    // ------------------------------------------------------------------------------------------ creation

    @Test
    void createsAnOpenDebtWithoutTermAndTheInitialPrincipalWithoutTouchingExpensesIncomesOrCash() {
        Fx fx = fixture();
        Snapshot before = snapshot(fx);

        DebtResponse debt = createInterestOnly(fx, "30000000", LocalDate.of(2024, 11, 23), CapitalMovementDatePrecision.APPROXIMATE, LocalDate.of(2024, 6, 1));

        assertThat(debt.repaymentMode()).isEqualTo("INTEREST_ONLY");
        assertThat(debt.sourceType()).isEqualTo("MANUAL");
        assertThat(debt.installmentCount()).isNull();
        assertThat(debt.installmentAmount()).isNull();
        assertThat(debt.endDate()).isNull();
        assertThat(debt.startDate()).isEqualTo(LocalDate.of(2024, 11, 23)); // operational start, not the disbursement
        assertThat(debt.periodicInterestRate()).isEqualByComparingTo("0.01");
        assertThat(debt.interestPeriod()).isEqualTo("MONTHLY");
        assertThat(debt.totalAmount()).isEqualByComparingTo("30000000");
        assertThat(debt.scheduledTotalAmount()).isEqualByComparingTo("30000000");
        assertThat(debt.remainingAmount()).isEqualByComparingTo("30000000");
        assertThat(debt.interest().expectedInterestPerPeriod()).isEqualByComparingTo("300000");
        assertThat(debt.interest().nominalAnnualRate()).isEqualByComparingTo("0.12");
        assertThat(debt.interest().effectiveAnnualRate()).isEqualByComparingTo("0.126825");
        assertThat(debt.interest().interestPaidTotal()).isEqualByComparingTo("0");
        assertThat(debt.interest().interestPaymentsCount()).isZero();
        assertThat(debt.interest().lastInterestPaymentDate()).isNull();
        assertThat(debt.capital().initialPrincipal()).isEqualByComparingTo("30000000");
        assertThat(debt.capital().additionalDisbursementsTotal()).isEqualByComparingTo("0");
        assertThat(debt.capital().totalDisbursed()).isEqualByComparingTo("30000000");
        assertThat(debt.capital().capitalAmortized()).isEqualByComparingTo("0");
        assertThat(debt.capital().pendingCapital()).isEqualByComparingTo("30000000");
        assertThat(debt.capital().consistent()).isTrue();

        List<DebtCapitalMovementResponse> movements = listMovementsPort.listCapitalMovements(fx.accountId(), debt.id());
        assertThat(movements).hasSize(1);
        assertThat(movements.getFirst().movementType()).isEqualTo("INITIAL_PRINCIPAL");
        assertThat(movements.getFirst().amount()).isEqualByComparingTo("30000000");
        assertThat(movements.getFirst().cashEffect()).isEqualTo("NONE");
        assertThat(movements.getFirst().datePrecision()).isEqualTo("APPROXIMATE");
        assertThat(movements.getFirst().movementDate()).isEqualTo(LocalDate.of(2024, 6, 1));
        assertThat(auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_REGISTERED")).isEqualTo(1);

        // no expense, income, payment or cash movement was created; analytics are identical
        Snapshot after = snapshot(fx);
        assertThat(after).isEqualTo(before);
        assertThat(count("debt_payments WHERE account_id = " + fx.accountId())).isZero();
    }

    @Test
    void initialPrincipalDatePrecisionDefaultsToUnknownAndTheDateIsOptional() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "1000000");
        DebtCapitalMovementResponse initial = listMovementsPort.listCapitalMovements(fx.accountId(), debt.id()).getFirst();
        assertThat(initial.datePrecision()).isEqualTo("UNKNOWN");
        assertThat(initial.movementDate()).isNull();
    }

    @Test
    void rejectsInstallmentsAndInvalidRatesAndWritesNothing() {
        Fx fx = fixture();
        currentUser.set(fx.partA());
        long debtsBefore = count("debts WHERE account_id = " + fx.accountId());
        assertCode(() -> createDebtPort.createManualDebt(new CreateManualDebtCommand(fx.accountId(), null, "X", null, cop("1000"), 12, null, D1, null, null, null,
                DebtRepaymentMode.INTEREST_ONLY, ONE_PERCENT, null, null, null, null)), "DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED");
        assertCode(() -> createDebtPort.createManualDebt(new CreateManualDebtCommand(fx.accountId(), null, "X", null, cop("1000"), null, cop("100"), D1, null, null, null,
                DebtRepaymentMode.INTEREST_ONLY, ONE_PERCENT, null, null, null, null)), "DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED");
        for (String rate : new String[]{"0", "-0.01", "1.5", "0.0123456"}) {
            assertCode(() -> createDebtPort.createManualDebt(new CreateManualDebtCommand(fx.accountId(), null, "X", null, cop("1000"), null, null, D1, null, null, null,
                    DebtRepaymentMode.INTEREST_ONLY, new BigDecimal(rate), null, null, null, null)), "DEBT_INTEREST_RATE_INVALID");
        }
        assertCode(() -> createDebtPort.createManualDebt(new CreateManualDebtCommand(fx.accountId(), null, "X", null, cop("1000"), null, null, D1, null, null, null,
                DebtRepaymentMode.INTEREST_ONLY, null, null, null, null, null)), "DEBT_INTEREST_RATE_INVALID");
        assertCode(() -> createDebtPort.createManualDebt(new CreateManualDebtCommand(fx.accountId(), null, "X", null, cop("1000"), null, null, D1, null, null, null,
                DebtRepaymentMode.STANDARD, ONE_PERCENT, null, null, null, null)), "DEBT_INTEREST_RATE_INVALID");
        assertThat(count("debts WHERE account_id = " + fx.accountId())).isEqualTo(debtsBefore);
        assertThat(count("debt_capital_movements WHERE account_id = " + fx.accountId())).isZero();
    }

    @Test
    void failedAuditOnCreationRollsBackTheDebtAndItsInitialPrincipal() {
        Fx fx = fixture();
        auditPort.fail.set(true);
        assertThatThrownBy(() -> createInterestOnly(fx, "1000")).isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(count("debts WHERE account_id = " + fx.accountId())).isZero();
        assertThat(count("debt_capital_movements WHERE account_id = " + fx.accountId())).isZero();
    }

    // ------------------------------------------------------------------------------------------ payments

    @Test
    void interestOnlyCapitalOnlyMixedAndFullSettlementBehaveAsDocumented() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "50000000");

        var interestOnly = pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "500000", D1);
        assertThat(interestOnly.payment().paymentKind()).isEqualTo("INTEREST_ONLY");
        assertThat(interestOnly.debt().remainingAmount()).isEqualByComparingTo("50000000");
        assertThat(interestOnly.debt().state()).isEqualTo("ACTIVE");
        assertThat(interestOnly.debt().interest().interestPaidTotal()).isEqualByComparingTo("500000");
        assertThat(interestOnly.debt().interest().interestPaymentsCount()).isEqualTo(1);
        assertThat(interestOnly.debt().interest().lastInterestPaymentDate()).isEqualTo(D1);

        var capitalOnly = pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "10000000", "0", D2);
        assertThat(capitalOnly.payment().paymentKind()).isEqualTo("CAPITAL_ONLY");
        assertThat(capitalOnly.debt().remainingAmount()).isEqualByComparingTo("40000000");
        assertThat(capitalOnly.debt().capital().capitalAmortized()).isEqualByComparingTo("10000000");
        assertThat(capitalOnly.debt().capital().pendingCapital()).isEqualByComparingTo("40000000");
        assertThat(capitalOnly.debt().capital().consistent()).isTrue();
        assertThat(capitalOnly.debt().interest().interestPaidTotal()).isEqualByComparingTo("500000"); // an extra capital payment adds no interest

        var mixed = pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "5000000", "400000", LocalDate.of(2026, 5, 1));
        assertThat(mixed.payment().paymentKind()).isEqualTo("MIXED");
        assertThat(mixed.debt().remainingAmount()).isEqualByComparingTo("35000000"); // only the capital reduces the balance
        assertThat(mixed.debt().interest().interestPaidTotal()).isEqualByComparingTo("900000");
        assertThat(mixed.debt().interest().interestPaymentsCount()).isEqualTo(2);
        assertThat(mixed.debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("350000");

        // final settlement (capital + the last period's interest in the same payment)
        var settled = pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "35000000", "350000", LocalDate.of(2026, 6, 1));
        assertThat(settled.debt().state()).isEqualTo("PAID");
        assertThat(settled.debt().remainingAmount()).isEqualByComparingTo("0");
        assertThat(settled.debt().interest().interestPaidTotal()).isEqualByComparingTo("1250000");
        assertThat(settled.debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("0");
        assertThat(settled.debt().capital().consistent()).isTrue();

        // an interest after PAID is rejected
        assertCode(() -> pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "350000", LocalDate.of(2026, 7, 1)), "DEBT_ALREADY_PAID");
        assertThat(count("debt_payments WHERE debt_id = " + debt.id())).isEqualTo(4);
    }

    @Test
    void paymentRulesAreUnchangedAndCancelledPaymentsAreExcludedFromTheTotals() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "50000000");
        assertCode(() -> pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "50000001", "0", D1), "DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE");
        assertCode(() -> pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "0", D1), "DEBT_PAYMENT_AMOUNT_INVALID");
        assertCode(() -> pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "100", "10", D1), "DEBT_PAYMENT_CAPITAL_PAYMENT_INTEREST_NOT_ALLOWED");

        var interest = pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "500000", D1);
        var capital = pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "10000000", "0", D2);
        currentUser.set(fx.partA());
        cancelPaymentPort.cancelDebtPayment(fx.accountId(), debt.id(), interest.payment().id());
        cancelPaymentPort.cancelDebtPayment(fx.accountId(), debt.id(), capital.payment().id());
        DebtResponse after = debt(fx, debt.id());
        assertThat(after.remainingAmount()).isEqualByComparingTo("50000000");
        assertThat(after.interest().interestPaidTotal()).isEqualByComparingTo("0");
        assertThat(after.interest().interestPaymentsCount()).isZero();
        assertThat(after.interest().lastInterestPaymentDate()).isNull();
        assertThat(after.capital().capitalAmortized()).isEqualByComparingTo("0");
        assertThat(after.capital().consistent()).isTrue();
    }

    @Test
    void expectedInterestFollowsTheCurrentBalance() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "50000000");
        assertThat(debt.interest().expectedInterestPerPeriod()).isEqualByComparingTo("500000");
        assertThat(pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "5000000", "0", D1).debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("450000");
        assertThat(pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "5000000", "0", D1).debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("400000");
        assertThat(pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "10000000", "0", D1).debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("300000");
        assertThat(pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "30000000", "0", D1).debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("0");
    }

    // ------------------------------------------------------------------------------------------ projection

    @Test
    void projectionSimulatesAnExtraCapitalPaymentWithoutWritingAnything() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "50000000");
        pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "500000", D1);
        String debtRow = row("debts", debt.id());
        long payments = count("debt_payments"), movements = count("debt_capital_movements"), audits = count("audit_events"), expenses = count("expenses");
        Snapshot before = snapshot(fx);

        currentUser.set(fx.partA());
        InterestProjectionResponse base = projectionPort.getInterestProjection(fx.accountId(), debt.id(), null);
        assertThat(base.currentBalance()).isEqualByComparingTo("50000000");
        assertThat(base.periodicInterestRate()).isEqualByComparingTo("0.01");
        assertThat(base.expectedInterest()).isEqualByComparingTo("500000");
        assertThat(base.extraCapital()).isNull();
        assertThat(base.balanceAfter()).isNull();

        InterestProjectionResponse sim = projectionPort.getInterestProjection(fx.accountId(), debt.id(), new BigDecimal("10000000"));
        assertThat(sim.extraCapital()).isEqualByComparingTo("10000000");
        assertThat(sim.balanceAfter()).isEqualByComparingTo("40000000");
        assertThat(sim.expectedInterestAfter()).isEqualByComparingTo("400000");
        assertThat(sim.monthlySaving()).isEqualByComparingTo("100000");
        assertThat(projectionPort.getInterestProjection(fx.accountId(), debt.id(), new BigDecimal("50000000")).balanceAfter()).isEqualByComparingTo("0");

        for (String invalid : new String[]{"50000000.01", "60000000", "0", "-1"}) {
            assertCode(() -> projectionPort.getInterestProjection(fx.accountId(), debt.id(), new BigDecimal(invalid)), "INTEREST_PROJECTION_EXTRA_CAPITAL_INVALID");
        }

        assertThat(row("debts", debt.id())).isEqualTo(debtRow);
        assertThat(count("debt_payments")).isEqualTo(payments);
        assertThat(count("debt_capital_movements")).isEqualTo(movements);
        assertThat(count("audit_events")).isEqualTo(audits);
        assertThat(count("expenses")).isEqualTo(expenses);
        assertThat(snapshot(fx)).isEqualTo(before);
    }

    @Test
    void projectionIsOnlyAvailableForInterestOnlyDebts() {
        Fx fx = fixture();
        DebtResponse scheduled = createScheduled(fx, "1000000", 10, "110000");
        assertCode(() -> projectionPort.getInterestProjection(fx.accountId(), scheduled.id(), null), "DEBT_NOT_INTEREST_ONLY");
    }

    // ------------------------------------------------------------------------------------------ capital movements

    @Test
    void initialPrincipalPlusAdditionalDisbursementGivesFiftyMillionAndCanBeCancelled() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000", LocalDate.of(2024, 11, 23), CapitalMovementDatePrecision.UNKNOWN, null);
        Snapshot before = snapshot(fx);

        var registered = disburse(fx, debt.id(), "20000000", LocalDate.of(2025, 12, 1), CapitalMovementDatePrecision.APPROXIMATE);
        assertThat(registered.movement().movementType()).isEqualTo("ADDITIONAL_DISBURSEMENT");
        assertThat(registered.movement().cashEffect()).isEqualTo("NONE");
        assertThat(registered.movement().datePrecision()).isEqualTo("APPROXIMATE");
        assertThat(registered.movement().status()).isEqualTo("ACTIVE");
        DebtResponse d = registered.debt();
        assertThat(d.totalAmount()).isEqualByComparingTo("50000000");
        assertThat(d.scheduledTotalAmount()).isEqualByComparingTo("50000000");
        assertThat(d.remainingAmount()).isEqualByComparingTo("50000000");
        assertThat(d.capital().initialPrincipal()).isEqualByComparingTo("30000000");
        assertThat(d.capital().additionalDisbursementsTotal()).isEqualByComparingTo("20000000");
        assertThat(d.capital().totalDisbursed()).isEqualByComparingTo("50000000");
        assertThat(d.capital().pendingCapital()).isEqualByComparingTo("50000000");
        assertThat(d.capital().consistent()).isTrue();
        assertThat(d.interest().expectedInterestPerPeriod()).isEqualByComparingTo("500000");
        assertThat(auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_REGISTERED")).isEqualTo(2);

        currentUser.set(fx.partA());
        List<DebtCapitalMovementResponse> list = listMovementsPort.listCapitalMovements(fx.accountId(), debt.id());
        assertThat(list).extracting(DebtCapitalMovementResponse::movementType).containsExactly("INITIAL_PRINCIPAL", "ADDITIONAL_DISBURSEMENT");

        // no income, expense or cash movement
        assertThat(snapshot(fx)).isEqualTo(before);

        cancelMovementPort.cancelCapitalMovement(fx.accountId(), debt.id(), registered.movement().id());
        DebtResponse cancelled = debt(fx, debt.id());
        assertThat(cancelled.totalAmount()).isEqualByComparingTo("30000000");
        assertThat(cancelled.remainingAmount()).isEqualByComparingTo("30000000");
        assertThat(cancelled.capital().additionalDisbursementsTotal()).isEqualByComparingTo("0");
        assertThat(cancelled.capital().consistent()).isTrue();
        assertThat(listMovementsPort.listCapitalMovements(fx.accountId(), debt.id())).extracting(DebtCapitalMovementResponse::status).containsExactly("ACTIVE", "CANCELLED");
        assertThat(auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_CANCELLED")).isEqualTo(1);
        assertCode(() -> cancelMovementPort.cancelCapitalMovement(fx.accountId(), debt.id(), registered.movement().id()), "CAPITAL_MOVEMENT_ALREADY_CANCELLED");
        assertThat(snapshot(fx)).isEqualTo(before);
    }

    @Test
    void theInitialPrincipalCannotBeCancelledNorAnotherDebtsMovement() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        DebtResponse other = createInterestOnly(fx, "10000000");
        long initial = listMovementsPort.listCapitalMovements(fx.accountId(), debt.id()).getFirst().id();
        assertCode(() -> cancelMovementPort.cancelCapitalMovement(fx.accountId(), debt.id(), initial), "CAPITAL_MOVEMENT_INITIAL_NOT_CANCELLABLE");
        assertCode(() -> cancelMovementPort.cancelCapitalMovement(fx.accountId(), other.id(), initial), "DEBT_CAPITAL_MOVEMENT_NOT_FOUND");
        assertThat(debt(fx, debt.id()).totalAmount()).isEqualByComparingTo("30000000");
    }

    @Test
    void aDisbursementCannotBeCancelledWhenTheAmortizedCapitalWouldExceedTheNewTotal() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        var registered = disburse(fx, debt.id(), "20000000", null, null);
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "35000000", "0", D1); // pending 15M < 20M
        String debtRow = row("debts", debt.id());
        assertCode(() -> cancelMovementPort.cancelCapitalMovement(fx.accountId(), debt.id(), registered.movement().id()), "CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE");
        assertThat(row("debts", debt.id())).isEqualTo(debtRow);
        assertThat(listMovementsPort.listCapitalMovements(fx.accountId(), debt.id()).get(1).status()).isEqualTo("ACTIVE");
        assertThat(auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_CANCELLED")).isZero();

        // paying less leaves enough pending capital: the cancellation is then allowed and the invariants still hold
        Fx fx2 = fixture();
        DebtResponse debt2 = createInterestOnly(fx2, "30000000");
        var m2 = disburse(fx2, debt2.id(), "20000000", null, null);
        pay(fx2, debt2.id(), DebtPaymentType.CAPITAL_PAYMENT, "10000000", "0", D1); // pending 40M >= 20M
        currentUser.set(fx2.partA());
        cancelMovementPort.cancelCapitalMovement(fx2.accountId(), debt2.id(), m2.movement().id());
        DebtResponse d = debt(fx2, debt2.id());
        assertThat(d.totalAmount()).isEqualByComparingTo("30000000");
        assertThat(d.remainingAmount()).isEqualByComparingTo("20000000");
        assertThat(d.capital().capitalAmortized()).isEqualByComparingTo("10000000");
        assertThat(d.capital().consistent()).isTrue();
    }

    @Test
    void revertingACapitalPaymentAfterADisbursementIsLimitedByTheUpdatedTotal() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        disburse(fx, debt.id(), "20000000", null, null);
        var capital = pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "50000000", "0", D1);
        assertThat(capital.debt().state()).isEqualTo("PAID");
        currentUser.set(fx.partA());
        cancelPaymentPort.cancelDebtPayment(fx.accountId(), debt.id(), capital.payment().id());
        DebtResponse restored = debt(fx, debt.id());
        assertThat(restored.state()).isEqualTo("ACTIVE");
        assertThat(restored.remainingAmount()).isEqualByComparingTo("50000000");
        assertThat(restored.capital().consistent()).isTrue();
    }

    @Test
    void disbursementsAreRejectedOnPaidCancelledAndScheduledDebtsAndWithCashInflow() {
        Fx fx = fixture();
        DebtResponse paid = createInterestOnly(fx, "1000000");
        pay(fx, paid.id(), DebtPaymentType.CAPITAL_PAYMENT, "1000000", "0", D1);
        assertCode(() -> disburse(fx, paid.id(), "10", null, null), "CAPITAL_MOVEMENT_DEBT_PAID");

        DebtResponse cancelled = createInterestOnly(fx, "1000000");
        currentUser.set(fx.partA());
        cancelDebtPort.cancelDebt(fx.accountId(), cancelled.id());
        assertCode(() -> disburse(fx, cancelled.id(), "10", null, null), "CAPITAL_MOVEMENT_DEBT_CANCELLED");

        DebtResponse scheduled = createScheduled(fx, "1000000", 10, "110000");
        assertCode(() -> disburse(fx, scheduled.id(), "10", null, null), "DEBT_NOT_INTEREST_ONLY");
        assertThat(count("debt_capital_movements WHERE debt_id = " + scheduled.id())).isZero();

        DebtResponse open = createInterestOnly(fx, "1000000");
        Snapshot before = snapshot(fx);
        currentUser.set(fx.partA());
        assertCode(() -> registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), open.id(),
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop("500000"), LocalDate.of(2026, 1, 5), CapitalMovementDatePrecision.EXACT, CapitalMovementCashEffect.CASH_INFLOW, null)),
                "CAPITAL_MOVEMENT_CASH_INFLOW_NOT_SUPPORTED");
        assertCode(() -> registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), open.id(),
                CapitalMovementType.INITIAL_PRINCIPAL, cop("500000"), null, null, null, null)), "CAPITAL_MOVEMENT_TYPE_INVALID");
        assertCode(() -> registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), open.id(),
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, Money0.ZERO, null, null, null, null)), "CAPITAL_MOVEMENT_AMOUNT_INVALID");
        assertCode(() -> registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), open.id(),
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop("500000"), null, CapitalMovementDatePrecision.EXACT, null, null)), "CAPITAL_MOVEMENT_DATE_INVALID");
        assertThat(debt(fx, open.id()).totalAmount()).isEqualByComparingTo("1000000");
        assertThat(count("debt_capital_movements WHERE debt_id = " + open.id())).isEqualTo(1);
        assertThat(snapshot(fx)).isEqualTo(before); // a rejected cash inflow generated no income
    }

    @Test
    void failedAuditRollsBackTheDisbursementAndTheTotalIncrease() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        String debtRow = row("debts", debt.id());
        auditPort.fail.set(true);
        assertThatThrownBy(() -> disburse(fx, debt.id(), "20000000", null, null)).isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(row("debts", debt.id())).isEqualTo(debtRow);
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id())).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------ concurrency

    @Test
    void twoSimultaneousDisbursementsAreSerializedByTheDebtLock() throws Exception {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        List<Object> results = race(() -> disburse(fx, debt.id(), "10000000", null, null), () -> disburse(fx, debt.id(), "20000000", null, null));
        assertThat(results).noneMatch(r -> r instanceof DomainException);
        DebtResponse d = debt(fx, debt.id());
        assertThat(d.totalAmount()).isEqualByComparingTo("60000000");
        assertThat(d.remainingAmount()).isEqualByComparingTo("60000000");
        assertThat(d.capital().additionalDisbursementsTotal()).isEqualByComparingTo("30000000");
        assertThat(d.capital().consistent()).isTrue();
    }

    @Test
    void twoSimultaneousCapitalPaymentsNeverExceedTheBalance() throws Exception {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "50000000");
        List<Object> results = race(() -> pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "30000000", "0", D1), () -> pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "30000000", "0", D2));
        assertThat(results.stream().filter(r -> r instanceof DomainException).count()).isEqualTo(1);
        DebtResponse d = debt(fx, debt.id());
        assertThat(d.remainingAmount()).isEqualByComparingTo("20000000");
        assertThat(d.capital().consistent()).isTrue();
    }

    @Test
    void aDisbursementRacingAFullSettlementLeavesAConsistentDebt() throws Exception {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "50000000");
        race(() -> disburse(fx, debt.id(), "10000000", null, null), () -> pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "50000000", "0", D1));
        DebtResponse d = debt(fx, debt.id());
        assertThat(d.capital().consistent()).isTrue();
        assertThat(List.of("0.00", "10000000.00")).contains(d.remainingAmount().setScale(2).toPlainString());
        assertThat(d.state()).isEqualTo(d.remainingAmount().signum() == 0 ? "PAID" : "ACTIVE");
    }

    // ------------------------------------------------------------------------------------------ isolation and authorization

    @Test
    void accountsAreIsolatedAndOnlyActiveMembersOperate() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long movementId = listMovementsPort.listCapitalMovements(fx.accountId(), debt.id()).getFirst().id();

        // a participant of another account cannot read or write this account's debt
        currentUser.set(fx.otherPart());
        assertThatThrownBy(() -> listMovementsPort.listCapitalMovements(fx.accountId(), debt.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> projectionPort.getInterestProjection(fx.accountId(), debt.id(), null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), debt.id(),
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop("10"), null, null, null, null))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> cancelMovementPort.cancelCapitalMovement(fx.accountId(), debt.id(), movementId)).isInstanceOf(NotFoundException.class);

        // the debt does not exist in the other account even for its own member
        assertThatThrownBy(() -> listMovementsPort.listCapitalMovements(fx.otherAccountId(), debt.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> projectionPort.getInterestProjection(fx.otherAccountId(), debt.id(), null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.otherAccountId(), debt.id(),
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop("10"), null, null, null, null))).isInstanceOf(NotFoundException.class);
        assertThat(debt(fx, debt.id()).totalAmount()).isEqualByComparingTo("30000000");

        // another member of the same account has the same permissions as for payments
        currentUser.set(fx.partB());
        assertThat(listMovementsPort.listCapitalMovements(fx.accountId(), debt.id())).hasSize(1);
        assertThat(registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), debt.id(),
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop("10"), null, null, null, null)).debt().totalAmount()).isEqualByComparingTo("30000010");
    }

    @Test
    void anInactiveAccountRejectsWrites() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        jdbc.update("UPDATE accounts SET status = 'INACTIVE' WHERE id = ?", fx.accountId());
        currentUser.set(fx.partA());
        assertThatThrownBy(() -> registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), debt.id(),
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop("10"), null, null, null, null))).isInstanceOf(ForbiddenOperationException.class);
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id())).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------ compatibility

    @Test
    void scheduledDebtsKeepTheirResponsesAndBehaviourExceptForTheNewDefaultFields() {
        Fx fx = fixture();
        DebtResponse libranza = createScheduled(fx, "1200000", 12, "110000");
        DebtResponse open = createScheduled(fx, "500000", null, null);

        assertThat(libranza.repaymentMode()).isEqualTo("STANDARD");
        assertThat(libranza.periodicInterestRate()).isNull();
        assertThat(libranza.interestPeriod()).isNull();
        assertThat(libranza.originatedOn()).isNull();
        assertThat(libranza.interest()).isNull();
        assertThat(libranza.capital()).isNull();
        assertThat(libranza.installmentCount()).isEqualTo(12);
        assertThat(libranza.installmentAmount()).isEqualByComparingTo("110000");
        assertThat(libranza.scheduledTotalAmount()).isEqualByComparingTo("1320000");
        assertThat(libranza.endDate()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(open.scheduledTotalAmount()).isEqualByComparingTo("500000");
        assertThat(open.endDate()).isNull();
        assertThat(count("debt_capital_movements WHERE account_id = " + fx.accountId())).isZero();
        assertThat(auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_REGISTERED")).isZero();

        var payment = pay(fx, libranza.id(), DebtPaymentType.INSTALLMENT, "100000", "10000", D1);
        assertThat(payment.payment().paymentKind()).isEqualTo("MIXED"); // derived for every debt, additive
        assertThat(payment.debt().remainingAmount()).isEqualByComparingTo("1100000");
        assertThat(payment.debt().interest()).isNull();
        assertThat(payment.debt().capital()).isNull();
        assertCode(() -> pay(fx, libranza.id(), DebtPaymentType.CAPITAL_PAYMENT, "2000000", "0", D1), "DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE");
    }

    @Test
    void aDebtInsertedByAnOlderApplicationIsReadAsScheduledInstallments() {
        Fx fx = fixture();
        long id = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.partA(), "MANUAL", "Hipoteca sintética", 100000000, 100000000, "COP", 90000000, "COP", LocalDate.of(2026, 1, 1), "ACTIVE");
        DebtResponse debt = debt(fx, id);
        assertThat(debt.repaymentMode()).isEqualTo("STANDARD");
        assertThat(debt.interest()).isNull();
        assertThat(debt.capital()).isNull();
        assertThat(debt.remainingAmount()).isEqualByComparingTo("90000000");
    }

    @Test
    void listingMixesBothModesWithGroupedTotalsPerDebt() {
        Fx fx = fixture();
        DebtResponse a = createInterestOnly(fx, "50000000");
        DebtResponse b = createInterestOnly(fx, "30000000");
        DebtResponse scheduled = createScheduled(fx, "1200000", 12, "110000");
        pay(fx, a.id(), DebtPaymentType.INSTALLMENT, "0", "500000", D1);
        pay(fx, a.id(), DebtPaymentType.INSTALLMENT, "0", "500000", D2);
        pay(fx, b.id(), DebtPaymentType.INSTALLMENT, "2000000", "300000", D1);
        disburse(fx, b.id(), "20000000", null, null);

        currentUser.set(fx.partA());
        List<DebtResponse> list = listDebtsPort.listDebts(new ListDebtsQuery(fx.accountId(), DebtState.ACTIVE, null, null, null, null, PageQuery.of(0, 20), null)).content();
        assertThat(list).hasSize(3);
        DebtResponse la = list.stream().filter(d -> d.id().equals(a.id())).findFirst().orElseThrow();
        DebtResponse lb = list.stream().filter(d -> d.id().equals(b.id())).findFirst().orElseThrow();
        DebtResponse ls = list.stream().filter(d -> d.id().equals(scheduled.id())).findFirst().orElseThrow();
        assertThat(la.interest().interestPaidTotal()).isEqualByComparingTo("1000000");
        assertThat(la.interest().interestPaymentsCount()).isEqualTo(2);
        assertThat(la.interest().lastInterestPaymentDate()).isEqualTo(D2);
        assertThat(la.capital().totalDisbursed()).isEqualByComparingTo("50000000");
        assertThat(lb.interest().interestPaidTotal()).isEqualByComparingTo("300000");
        assertThat(lb.capital().initialPrincipal()).isEqualByComparingTo("30000000");
        assertThat(lb.capital().additionalDisbursementsTotal()).isEqualByComparingTo("20000000");
        assertThat(lb.capital().capitalAmortized()).isEqualByComparingTo("2000000");
        assertThat(lb.capital().pendingCapital()).isEqualByComparingTo("48000000");
        assertThat(lb.remainingAmount()).isEqualByComparingTo("48000000");
        assertThat(lb.capital().consistent()).isTrue();
        assertThat(ls.interest()).isNull();
        assertThat(ls.capital()).isNull();
    }

    /** BigDecimal zero helper kept local to this test class. */
    private static final class Money0 {
        static final com.easyfinance.shared.domain.Money ZERO = com.easyfinance.shared.domain.Money.zeroCop();
    }
}
