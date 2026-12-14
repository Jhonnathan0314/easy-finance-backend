package com.easyfinance.forecasts.application.usecase;

import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.application.service.LiquiditySnapshotService;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.mockito.ArgumentMatchers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ForecastUseCaseTest {
    private LiquidityContext context;
    private JdbcTemplate jdbc;
    private FinancialFlowsRepositoryPort events;
    private LiquiditySnapshotService snapshots;
    private PeriodResolutionService periods;
    private BudgetExpenseExecutionQueryPort budgetExecution;
    private ForecastUseCase useCase;

    @BeforeEach
    void setUp() {
        context = mock(LiquidityContext.class); jdbc = mock(JdbcTemplate.class); events = mock(FinancialFlowsRepositoryPort.class);
        snapshots = mock(LiquiditySnapshotService.class); periods = mock(PeriodResolutionService.class);
        budgetExecution = mock(BudgetExpenseExecutionQueryPort.class);
        when(context.today()).thenReturn(LocalDate.of(2026, 12, 13));
        when(snapshots.cutoff(1L)).thenReturn(Optional.empty());
        when(snapshots.at(eq(1L), any(LocalDate.class))).thenReturn(new LiquiditySnapshotService.Snapshot(LocalDate.of(2026, 12, 13), BigDecimal.ZERO, BigDecimal.ZERO, false, false, 0, 0, List.of(), List.of(), List.of()));
        when(periods.resolver(eq(1L), any(), isNull())).thenReturn(PeriodResolver.calendar());
        when(events.eventAggregates(anyLong(), any(LocalDate.class), any(LocalDate.class), isNull(), isNull())).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(BigDecimal.class), any(Object[].class))).thenReturn(BigDecimal.ZERO);
        when(budgetExecution.sumManualExecutionByCategoryScope(anyLong(), any(LocalDate.class), any(LocalDate.class), anyList())).thenReturn(java.util.Map.of());
        when(budgetExecution.sumManualExecutionByCategoryParticipantScope(anyLong(), any(LocalDate.class), any(LocalDate.class), anyList())).thenReturn(java.util.Map.of());
        useCase = new ForecastUseCase(context, jdbc, events, snapshots, periods, budgetExecution);
    }

    @Test
    void returnsThreeStatelessPeriodsAndUnknownOpeningLiquidity() {
        var view = useCase.forecast(1L, "BASE", 3, null, null, LocalDate.of(2026, 12, 13), null, null, new BigDecimal("100"), new BigDecimal("40"));

        assertThat(view.periods()).hasSize(3);
        assertThat(view.openingLiquidity().value()).isNull();
        assertThat(view.completeness()).isEqualTo("PARTIAL");
        assertThat(view.warnings()).contains("OPENING_LIQUIDITY_UNKNOWN_COR05");
        assertThat(view.periods().get(0).unknown().receivablesCapital().certainty()).isEqualTo("UNKNOWN");
        verify(events, atMost(1)).eventAggregates(anyLong(), any(LocalDate.class), any(LocalDate.class), isNull(), isNull());
    }

    @Test
    void scenarioFactorsAreExplicitAndDoNotCreateWrites() {
        var view = useCase.forecast(1L, "CONSERVATIVE", 3, null, null, LocalDate.of(2026, 12, 13), new BigDecimal("0.9"), new BigDecimal("1.1"), new BigDecimal("100"), new BigDecimal("40"));

        assertThat(view.assumptions()).contains("SCENARIO=CONSERVATIVE", "INCOME_FACTOR=0.9", "EXPENSE_FACTOR=1.1");
        verify(context, never()).writer(anyLong()); // read-only endpoint never exposes a writer path
        verify(context).reader(1L);
    }

    @Test
    void rejectsUnsupportedHorizonAndScenario() {
        assertThatThrownBy(() -> useCase.forecast(1L, "BASE", 4, null, null, null, null, null, null, null))
                .hasMessageContaining("horizon must be 3, 6 or 12");
        assertThatThrownBy(() -> useCase.forecast(1L, "CUSTOM", 3, null, null, null, null, null, null, null))
                .hasMessageContaining("scenario is invalid");
    }

    @Test
    void keepsOpeningLiquidityAndConfirmedFlowSeparateFromEstimatedValues() {
        when(snapshots.cutoff(1L)).thenReturn(Optional.of(LocalDate.of(2026, 1, 1)));
        when(snapshots.at(eq(1L), any(LocalDate.class))).thenReturn(new LiquiditySnapshotService.Snapshot(LocalDate.of(2026, 12, 13), new BigDecimal("1000"), BigDecimal.ZERO, true, false, 1, 1, List.of(), List.of(), List.of()));
        when(events.eventAggregates(anyLong(), any(LocalDate.class), any(LocalDate.class), any(LocalDate.class), isNull())).thenReturn(List.of(
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 12), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("200"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("200"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("200")),
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 14), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100")),
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 15), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100")),
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 16), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"))));

        var view = useCase.forecast(1L, "BASE", 3, null, null, LocalDate.of(2026, 12, 13), null, null, new BigDecimal("100"), BigDecimal.ZERO);

        assertThat(view.openingLiquidity().value()).isEqualByComparingTo("1000");
        assertThat(view.periods().get(0).confirmed().income().value()).isEqualByComparingTo("300");
        assertThat(view.periods().get(0).estimated().income().value()).isEqualByComparingTo("100");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1600");
    }

    @Test
    void doesNotAddOpeningDayOrHistoricalFlowsToOpeningLiquidity() {
        when(snapshots.cutoff(1L)).thenReturn(Optional.of(LocalDate.of(2026, 1, 1)));
        when(snapshots.at(eq(1L), any(LocalDate.class))).thenReturn(new LiquiditySnapshotService.Snapshot(LocalDate.of(2026, 12, 13), new BigDecimal("1000"), BigDecimal.ZERO, true, false, 1, 1, List.of(), List.of(), List.of()));
        when(events.eventAggregates(anyLong(), any(LocalDate.class), any(LocalDate.class), any(LocalDate.class), isNull())).thenReturn(List.of(
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 13), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("200"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("200"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("200")),
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 14), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100")),
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 15), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100")),
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 16), "INCOME", "INCOME", "OPERATING_INCOME", "OPERATING", true, "C", new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100"))));

        var view = useCase.forecast(1L, "BASE", 3, null, null, LocalDate.of(2026, 12, 13), null, null, null, null);

        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1300");
        assertThat(view.accumulatedDelta().value()).isEqualByComparingTo("300");
    }

    @Test
    void usesExplicitScenarioDefaultsAndAllowsOverrides() {
        var optimistic = useCase.forecast(1L, "OPTIMISTIC", 3, null, null, LocalDate.of(2026, 12, 13), null, null, new BigDecimal("100"), new BigDecimal("40"));
        assertThat(optimistic.assumptions()).contains("INCOME_FACTOR=1.10", "EXPENSE_FACTOR=0.90");

        var overridden = useCase.forecast(1L, "OPTIMISTIC", 3, null, null, LocalDate.of(2026, 12, 13), new BigDecimal("1.02"), new BigDecimal("0.98"), new BigDecimal("100"), new BigDecimal("40"));
        assertThat(overridden.assumptions()).contains("INCOME_FACTOR=1.02", "EXPENSE_FACTOR=0.98");
    }

    @Test
    void withheldInterestIsEconomicCostButNotCashOutflow() {
        when(events.eventAggregates(anyLong(), any(LocalDate.class), any(LocalDate.class), isNull(), isNull())).thenReturn(List.of(
                new FinancialFlowsRepositoryPort.EventAgg(LocalDate.of(2026, 12, 14), "DEBT_PAYMENT", "WITHHELD", "FINANCIAL_COST", "NONE", false, "V", new BigDecimal("50"), new BigDecimal("50"), new BigDecimal("50"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO)));

        var view = useCase.forecast(1L, "BASE", 3, null, null, LocalDate.of(2026, 12, 13), null, null, null, null);
        var confirmed = view.periods().get(0).confirmed();
        assertThat(confirmed.consumption().value()).isEqualByComparingTo("50");
        assertThat(confirmed.interest().value()).isEqualByComparingTo("50");
        assertThat(confirmed.cashOut().value()).isEqualByComparingTo("0");
    }

    @Test
    void keepsBudgetPlanAndProjectCommitmentSeparateAndNeverWrites() {
        when(jdbc.queryForObject(contains("project_commitments"), eq(BigDecimal.class), any(Object[].class))).thenReturn(new BigDecimal("80"));
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<ForecastUseCase.BudgetLine>>any(), any(Object[].class)))
                .thenReturn(List.of(new ForecastUseCase.BudgetLine(1L, 10L, com.easyfinance.budgets.domain.model.CategoryBudgetScope.EXACT, null, "MANUAL", null, new BigDecimal("100"))));
        when(budgetExecution.sumManualExecutionByCategoryScope(eq(1L), any(LocalDate.class), any(LocalDate.class), anyList()))
                .thenReturn(java.util.Map.of(10L, new BigDecimal("80")));

        var view = useCase.forecast(1L, "BASE", 3, null, null, LocalDate.of(2026, 12, 13), null, null, null, null);
        var estimated = view.periods().get(0).estimated();
        assertThat(estimated.committed().value()).isEqualByComparingTo("80");
        assertThat(estimated.budgetPlanned().value()).isEqualByComparingTo("100");
        assertThat(estimated.pendingBudget().value()).isEqualByComparingTo("20");
        assertThat(estimated.cashOut().value()).isEqualByComparingTo("20");
        assertThat(estimated.consumption().value()).isEqualByComparingTo("20");
        verify(context, never()).writer(anyLong());
    }

    @Test
    void enforcesReadPermissionBeforeProjection() {
        doThrow(new RuntimeException("not a member")).when(context).reader(1L);
        assertThatThrownBy(() -> useCase.forecast(1L, "BASE", 3, null, null, null, null, null, null, null)).hasMessage("not a member");
        verifyNoInteractions(events, snapshots, jdbc, periods);
    }
}
