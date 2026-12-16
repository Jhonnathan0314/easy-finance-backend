package com.easyfinance.expenses.application.usecase;

import com.easyfinance.liquidity.LiquidityITSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP/service path for a card closing with and without a bank source. */
class CreditCardClosingSettlementIT extends LiquidityITSupport {

    @Test
    void closesThroughTheServiceWithAnExplicitSettlementDateAndReplaysWithoutDuplicatingLiquidity() throws Exception {
        Fx fx = fixture();
        Legacy legacy = seedLegacy(fx);
        long bank = financialAccount(fx.admin(), fx.accountId(), "Settlement bank " + System.nanoTime(), "BANK_ACCOUNT", fx.admin().participantId());
        assertThat(opening(fx.admin(), fx.accountId(), bank, "2026-12-14", "1000000").status()).isEqualTo(200);
        long paidWithSource = expense(fx.accountId(), legacy.expCat(), legacy.pmCredit(), legacy.p1(), 125000, "2026-12-19", "PENDING", "SIMPLE", "ACTIVE");
        String body = "{\"paymentMethodId\":" + legacy.pmCredit() + ",\"from\":\"2026-12-15\",\"to\":\"2026-12-19\",\"targetState\":\"PAID\",\"expenseIds\":[" + paidWithSource + "],\"sourceFinancialAccountId\":" + bank + ",\"settlementDate\":\"2026-12-20\",\"idempotencyKey\":\"closing-it-000001\"}";

        Reply first = httpPost(fx.admin(), api(fx.accountId()) + "/expenses/credit-card-closing/confirm", body);
        assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
        assertThat(first.body().get("totalAmount").decimalValue()).isEqualByComparingTo("125000");
        assertThat(balanceOf(fx.admin(), fx.accountId(), bank, "2026-12-20")).isEqualByComparingTo("875000");

        Reply replay = httpPost(fx.admin(), api(fx.accountId()) + "/expenses/credit-card-closing/confirm", body);
        assertThat(replay.status()).as(replay.body().toString()).isEqualTo(200);
        assertThat(balanceOf(fx.admin(), fx.accountId(), bank, "2026-12-20")).isEqualByComparingTo("875000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM card_settlements WHERE account_id=? AND idempotency_key=?", Integer.class, fx.accountId(), "closing-it-000001")).isEqualTo(1);

        long paidWithoutSource = expense(fx.accountId(), legacy.expCat(), legacy.pmCredit(), legacy.p1(), 50000, "2026-12-19", "PENDING", "SIMPLE", "ACTIVE");
        String noSource = "{\"paymentMethodId\":" + legacy.pmCredit() + ",\"from\":\"2026-12-15\",\"to\":\"2026-12-19\",\"targetState\":\"PAID\",\"expenseIds\":[" + paidWithoutSource + "],\"idempotencyKey\":\"closing-it-000002\"}";
        assertThat(httpPost(fx.admin(), api(fx.accountId()) + "/expenses/credit-card-closing/confirm", noSource).status()).isEqualTo(200);
        assertThat(balanceOf(fx.admin(), fx.accountId(), bank, "2026-12-20")).isEqualByComparingTo("875000");
        assertThat(jdbc.queryForObject("SELECT payment_state FROM expenses WHERE account_id=? AND id=?", String.class, fx.accountId(), paidWithoutSource)).isEqualTo("PAID");
    }
}
