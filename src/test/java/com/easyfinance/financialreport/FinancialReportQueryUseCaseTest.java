package com.easyfinance.financialreport;

import com.easyfinance.financialflows.application.usecase.FinancialFlowsUseCase;
import com.easyfinance.financialreport.application.query.FinancialReportQuery;
import com.easyfinance.financialreport.application.usecase.FinancialReportQueryUseCase;
import com.easyfinance.forecasts.application.usecase.ForecastUseCase;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDate;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class FinancialReportQueryUseCaseTest {
    private LiquidityContext context;
    private FinancialReportQueryUseCase useCase;

    @BeforeEach
    void setUp() {
        context = mock(LiquidityContext.class);
        when(context.today()).thenReturn(LocalDate.of(2026, 12, 14));
        useCase = new FinancialReportQueryUseCase(mock(FinancialFlowsUseCase.class), mock(ForecastUseCase.class), context,
                mock(PeriodResolutionService.class), mock(JdbcTemplate.class), mock(com.easyfinance.analytics.application.port.out.AnalyticsQueryPort.class),
                mock(com.easyfinance.funds.application.usecase.FundQueryUseCase.class), mock(com.easyfinance.savings.application.usecase.SavingsGoalUseCase.class),
                mock(com.easyfinance.receivables.application.usecase.ReceivableUseCase.class), mock(com.easyfinance.assets.application.usecase.AssetUseCase.class),
                mock(com.easyfinance.projects.application.usecase.ProjectUseCase.class), mock(com.easyfinance.shared.application.CardObligationsPort.class), new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort.class));
    }

    @Test
    void rejectsFutureAndOversizedRangesBeforeReadingFinancialSources() {
        var future = new FinancialReportQuery(1L, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 15), null, null, null, null, null, null, List.of(), false, null, null, null, null);
        assertThatThrownBy(() -> useCase.query(future)).hasMessageContaining("to no puede estar en el futuro");
        var oversized = new FinancialReportQuery(1L, LocalDate.of(2010, 1, 1), LocalDate.of(2026, 1, 1), null, null, null, null, null, null, List.of(), false, null, null, null, null);
        assertThatThrownBy(() -> useCase.query(oversized)).hasMessageContaining("rango máximo");
    }

    @Test
    void defaultsToCoreSectionsWithoutCreatingASecondFinancialSource() {
        var request = new FinancialReportQuery(1L, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 14), null, null, null, null, null, null, null, false, null, null, null, null);
        org.assertj.core.api.Assertions.assertThat(request.effectiveSections()).containsExactly("ECONOMIC", "CASH", "POSITION", "CATEGORIES", "BUDGETS", "DEBTS", "RECEIVABLES", "CARDS", "FUNDS_GOALS", "GOALS", "PROJECTS", "ASSETS");
    }
}
