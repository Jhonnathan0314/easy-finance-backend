package com.easyfinance.assets.application.usecase;

import com.easyfinance.assets.application.port.out.AssetRepositoryPort;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.AssetRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.DebtPaymentRef;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.LinkedDebtRow;
import com.easyfinance.assets.application.port.out.AssetRepositoryPort.PaymentExpenseRef;
import com.easyfinance.assets.application.response.AssetViews.AssetView;
import com.easyfinance.assets.application.service.AssetAccess;
import com.easyfinance.assets.application.service.AssetAssembler;
import com.easyfinance.assets.domain.AssetKind;
import com.easyfinance.assets.domain.AssetScope;
import com.easyfinance.assets.domain.AssetState;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AssetFinancingUseCaseTest {
    @Test
    void treatsAStandardDebtWithoutCapitalMovementsAsCompleteWhenAmountsReconcile() {
        var context = mock(LiquidityContext.class);
        var access = mock(AssetAccess.class);
        var repository = mock(AssetRepositoryPort.class);
        var assembler = mock(AssetAssembler.class);
        var asset = new AssetRow(10, 1, "Casa 82", AssetKind.REAL_ESTATE, AssetScope.FAMILY, null, LocalDate.of(2025, 1, 1), "EXACT", null,
                AssetState.ACTIVE, null, 1, "hash", Instant.now(), Instant.now());
        var assetView = mock(AssetView.class);
        when(context.today()).thenReturn(LocalDate.of(2026, 12, 17));
        when(access.visible(1L, 10L)).thenReturn(asset);
        when(assembler.view(1L, asset, LocalDate.of(2026, 12, 17))).thenReturn(assetView);
        when(assetView.attributableValue()).thenReturn(new BigDecimal("300000000"));
        when(repository.activeLinkedDebts(1L, 10L)).thenReturn(List.of(
                new LinkedDebtRow(15, "Hipotecario Casa 82", "ACTIVE", new BigDecimal("153738000"), new BigDecimal("149271520"), BigDecimal.ZERO, 0)));
        when(repository.activeDebtPayments(1L, List.of(15L))).thenReturn(List.of(
                new DebtPaymentRef(57, 15, LocalDate.of(2026, 1, 2), "ACTIVE", new BigDecimal("1700000"), new BigDecimal("4466480"), new BigDecimal("1330000"))));
        when(repository.paymentExpenses(1L, List.of(57L))).thenReturn(List.of());

        var result = new AssetFinancingUseCase(context, access, repository, assembler).get(1L, 10L);

        assertThat(result.summary().capitalFinanced()).isEqualByComparingTo("153738000");
        assertThat(result.summary().capitalAmortized()).isEqualByComparingTo("4466480");
        assertThat(result.summary().capitalPending()).isEqualByComparingTo("149271520");
        assertThat(result.historicalDataComplete()).isTrue();
        assertThat(result.historicalLimitations()).isEmpty();
    }

    @Test
    void consolidatesPaidAndActiveDebtsAndPrefersReconciledExpenseWithoutDuplicatingTechnicalExpense() {
        var context = mock(LiquidityContext.class);
        var access = mock(AssetAccess.class);
        var repository = mock(AssetRepositoryPort.class);
        var assembler = mock(AssetAssembler.class);
        var asset = new AssetRow(10, 1, "Casa 82", AssetKind.REAL_ESTATE, AssetScope.FAMILY, null, LocalDate.of(2025, 1, 1), "EXACT", null,
                AssetState.ACTIVE, null, 1, "hash", Instant.now(), Instant.now());
        var assetView = mock(AssetView.class);
        when(context.today()).thenReturn(LocalDate.of(2026, 12, 17));
        when(access.visible(1L, 10L)).thenReturn(asset);
        when(assembler.view(1L, asset, LocalDate.of(2026, 12, 17))).thenReturn(assetView);
        when(assetView.attributableValue()).thenReturn(new BigDecimal("300000000"));
        when(repository.activeLinkedDebts(1L, 10L)).thenReturn(List.of(
                new LinkedDebtRow(15, "Hipotecario Casa 82", "ACTIVE", new BigDecimal("153738000"), new BigDecimal("149472476"), new BigDecimal("153738000"), 1),
                new LinkedDebtRow(21, "Cuota inicial", "PAID", new BigDecimal("5000000"), BigDecimal.ZERO, new BigDecimal("5000000"), 1)));
        when(repository.activeDebtPayments(1L, List.of(15L, 21L))).thenReturn(List.of(
                new DebtPaymentRef(57, 15, LocalDate.of(2026, 1, 2), "ACTIVE", new BigDecimal("1700000"), new BigDecimal("370000"), new BigDecimal("1330000")),
                new DebtPaymentRef(80, 21, LocalDate.of(2025, 2, 2), "ACTIVE", new BigDecimal("5000000"), new BigDecimal("5000000"), BigDecimal.ZERO)));
        when(repository.paymentExpenses(1L, List.of(57L, 80L))).thenReturn(List.of(
                new PaymentExpenseRef(57, 2852, "DEBT_PAYMENT cuota técnica", true, false, BigDecimal.ZERO),
                new PaymentExpenseRef(57, 1714, "Hipotecario enero", false, true, new BigDecimal("50000"))));

        var result = new AssetFinancingUseCase(context, access, repository, assembler).get(1L, 10L);

        assertThat(result.debts()).hasSize(2);
        assertThat(result.summary().capitalFinanced()).isEqualByComparingTo("158738000");
        assertThat(result.summary().capitalAmortized()).isEqualByComparingTo("5370000");
        assertThat(result.summary().interestPaid()).isEqualByComparingTo("1330000");
        assertThat(result.summary().excessPaid()).isEqualByComparingTo("50000");
        assertThat(result.summary().capitalPending()).isEqualByComparingTo("149472476");
        assertThat(result.summary().netWorth()).isEqualByComparingTo("150527524");
        assertThat(result.debts().get(0).payments().get(0).visibleExpenseId()).isEqualTo(1714L);
        assertThat(result.debts().get(0).payments().get(0).expenses()).extracting("id").containsExactly(2852L, 1714L);
        assertThat(result.debts().get(0).payments().get(0).excessAmount()).isEqualByComparingTo("50000");
        assertThat(result.historicalDataComplete()).isFalse();
        assertThat(result.historicalLimitations()).hasSize(1);
    }
}
