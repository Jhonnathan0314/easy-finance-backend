package com.easyfinance.forecasts.application.usecase;

import com.easyfinance.periods.PeriodsITSupport;
import com.easyfinance.periods.domain.PeriodType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-17 query/calculation coverage against the real PostgreSQL schema and views. */
class ForecastUseCaseIT extends PeriodsITSupport {

    @Autowired
    private ForecastUseCase forecasts;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void openingLiquidityDoesNotDoubleCountHistoricalFlowsAndUsesFutureConfirmedEvents() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long incomeCategory = jdbc.queryForObject(
                "INSERT INTO categories (account_id,name,normalized_name,type,status) VALUES (?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), "Forecast income " + System.nanoTime(), "forecast-income-" + System.nanoTime(), "INCOME", "ACTIVE");
        long financialAccount = jdbc.queryForObject(
                "INSERT INTO financial_accounts (account_id,name,normalized_name,kind,owner_participant_id,status) VALUES (?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, fx.accountId(), "Forecast bank " + System.nanoTime(), "forecast-bank-" + System.nanoTime(), "BANK_ACCOUNT", fx.admin());
        long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id=?", Long.class, fx.admin());
        jdbc.update("INSERT INTO financial_account_opening_balances (account_id,financial_account_id,balance_date,amount,idempotency_key,request_hash,created_by) VALUES (?,?,?,?,'forecast-open-" + System.nanoTime() + "','" + "a".repeat(64) + "',?)",
                fx.accountId(), financialAccount, LocalDate.of(2026, 12, 10), new BigDecimal("1000"), userId);
        jdbc.update("INSERT INTO incomes (account_id,category_id,participant_id,description,amount,currency,income_date,status,financial_account_id) VALUES (?,?,?,?,?,'COP',?,'ACTIVE',?)",
                fx.accountId(), incomeCategory, fx.admin(), "Historical already in opening", new BigDecimal("200"), LocalDate.of(2026, 12, 9), financialAccount);
        for (int day = 11; day <= 13; day++) {
            jdbc.update("INSERT INTO incomes (account_id,category_id,participant_id,description,amount,currency,income_date,status,financial_account_id) VALUES (?,?,?,?,?,'COP',?,'ACTIVE',?)",
                    fx.accountId(), incomeCategory, fx.admin(), "Future income", new BigDecimal("100"), LocalDate.of(2026, 12, day), financialAccount);
        }

        var view = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null,
                LocalDate.of(2026, 12, 10), null, null, null, null);

        assertThat(view.openingLiquidity().value()).isEqualByComparingTo("1000.00");
        assertThat(view.accumulatedDelta().value()).isEqualByComparingTo("300.00");
        assertThat(view.projectedLiquidity().value()).isEqualByComparingTo("1300.00");
        assertThat(view.periods().get(0).confirmed().income().value()).isEqualByComparingTo("300.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id=?", Integer.class, fx.accountId())).isEqualTo(4);
    }
}
