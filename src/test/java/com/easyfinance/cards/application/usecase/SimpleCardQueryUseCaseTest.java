package com.easyfinance.cards.application.usecase;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class SimpleCardQueryUseCaseTest {
    @Test
    void buildsTheApprovedFifteenthToFourteenthCycleAndFebruaryPayment() {
        var cycle = SimpleCardQueryUseCase.cycle(LocalDate.of(2026, 12, 20), 15, 2);
        assertThat(cycle.start()).isEqualTo(LocalDate.of(2026, 12, 15));
        assertThat(cycle.nextCut()).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(cycle.start().plusMonths(1).minusDays(1)).isEqualTo(LocalDate.of(2027, 1, 14));
        assertThat(cycle.paymentDate()).isEqualTo(LocalDate.of(2027, 2, 2));
    }

    @Test
    void clampsTheCycleAndPaymentToShortMonths() {
        var cycle = SimpleCardQueryUseCase.cycle(LocalDate.of(2027, 2, 28), 31, 30);
        assertThat(cycle.start()).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(cycle.nextCut()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(cycle.paymentDate()).isEqualTo(LocalDate.of(2027, 4, 30));
    }

    @Test
    void nextPaymentUsesOnlyUnpaidInstallmentsAndCapsAtCapitalPending() {
        assertThat(SimpleCardQueryUseCase.installmentObligation(
                LocalDate.of(2026, 10, 15), LocalDate.of(2026, 11, 20),
                new BigDecimal("500"), new BigDecimal("500"), new BigDecimal("1200")))
                .isEqualByComparingTo("500");
        assertThat(SimpleCardQueryUseCase.installmentObligation(
                LocalDate.of(2026, 10, 15), LocalDate.of(2027, 1, 20),
                new BigDecimal("500"), BigDecimal.ZERO, new BigDecimal("700")))
                .isEqualByComparingTo("700");
    }

    @Test
    void unconfiguredCardHasNoSyntheticCalendarDates() {
        var cycle = SimpleCardQueryUseCase.cycle(LocalDate.of(2026, 12, 20), null, null);
        assertThat(cycle.start()).isNull();
        assertThat(cycle.nextCut()).isNull();
        assertThat(cycle.paymentDate()).isNull();
    }
}
