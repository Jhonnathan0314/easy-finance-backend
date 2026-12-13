package com.easyfinance.cards;

import com.easyfinance.liquidity.LiquidityITSupport;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** Every optional filter of the card listings works alone, in any combination and absent; COR-05: installment debts older than the card link belong to the card. */
class CardsListFiltersIT extends LiquidityITSupport {

    private static String base(long a, long card) {
        return api(a) + "/card-accounts/" + card;
    }

    @Test
    void everyListingAcceptsNoFiltersAndEachFilterAlone() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long card = e.card();
        Actor admin = fx.admin();
        assertThat(httpPost(admin, base(a, card) + "/movements", "{\"kind\":\"FEE\",\"amount\":1000,\"movementDate\":\"2026-12-19\",\"idempotencyKey\":\"flt-mov-0001\"}").status()).isEqualTo(201);
        assertThat(httpPost(admin, base(a, card) + "/terms", "{\"effectiveFrom\":\"2026-12-01\",\"cutRule\":\"FIXED_DAY\",\"cutDay\":15,\"dueRule\":\"DAYS_AFTER_CUT\",\"dueDays\":20,\"idempotencyKey\":\"flt-terms-001\"}").status()).isEqualTo(201);
        assertThat(httpPost(admin, base(a, card) + "/statements", "{\"periodStart\":\"2026-12-15\",\"cutDate\":\"2026-12-19\",\"statementTotal\":1000,\"idempotencyKey\":\"flt-stmt-0001\"}").status()).isEqualTo(201);
        long stmt = jdbc.queryForObject("SELECT id FROM card_statements WHERE account_id = ?", Long.class, a);
        for (String q : new String[]{"", "?from=2026-12-01", "?to=2026-12-31", "?kind=FEE", "?status=ACTIVE", "?from=2026-12-01&to=2026-12-31", "?kind=FEE&status=ACTIVE", "?page=0&size=10", "?kind=INTEREST"}) {
            Reply r = httpGet(admin, base(a, card) + "/movements" + q);
            assertThat(r.status()).as("movements" + q + " " + r.body()).isEqualTo(200);
        }
        assertThat(httpGet(admin, base(a, card) + "/movements?kind=FEE").body().get("totalElements").asInt()).isEqualTo(1);
        assertThat(httpGet(admin, base(a, card) + "/movements?kind=INTEREST").body().get("totalElements").asInt()).isZero();
        for (String q : new String[]{"", "?status=ACTIVE", "?status=CANCELLED"}) {
            assertThat(httpGet(admin, base(a, card) + "/statements" + q).status()).as("statements" + q).isEqualTo(200);
        }
        assertThat(httpGet(admin, base(a, card) + "/statements/" + stmt + "/reconciliations").status()).isEqualTo(200);
        for (String q : new String[]{"", "?asOf=2026-12-20", "?from=2026-12-01", "?to=2027-01-31", "?from=2026-12-01&to=2027-01-31"}) {
            assertThat(httpGet(admin, base(a, card) + "/billing-periods" + q).status()).as("billing-periods" + q).isEqualTo(200);
        }
        for (String q : new String[]{"", "?asOf=2026-12-20", "?from=2026-12-20", "?to=2027-01-31"}) {
            assertThat(httpGet(admin, api(a) + "/cards/obligations" + q).status()).as("obligations" + q).isEqualTo(200);
        }
        for (String q : new String[]{"", "?asOf=2026-12-20"}) {
            assertThat(httpGet(admin, api(a) + "/cards/overview" + q).status()).as("overview" + q).isEqualTo(200);
            assertThat(httpGet(admin, base(a, card) + "/summary" + q).status()).as("summary" + q).isEqualTo(200);
        }
        assertThat(httpGet(admin, base(a, card) + "/terms").status()).isEqualTo(200);
        assertThat(httpGet(admin, base(a, card) + "/terms/history").status()).isEqualTo(200);
    }

    @Test
    void installmentDebtOlderThanTheCardLinkCountsInCompositionAndCupo() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);          // link credit method -> card effective 2026-12-15, installment purchase dated 2026-12-15 on that method
        long a = fx.accountId();
        long card = e.card();
        // COR-05: an installment purchase made BEFORE the opening and BEFORE the link existed, paid with the card's method
        long purchase = expense(a, e.legacy().expCat(), e.legacy().pmCredit(), e.legacy().p1(), 300_000, "2026-11-10", "PAID", "INSTALLMENT", "ACTIVE");
        debt(a, e.legacy().p1(), "INSTALLMENT_EXPENSE", purchase, "Cuotas COR-05", 300_000, "ACTIVE");
        Reply comp = httpPut(fx.admin(), base(a, card) + "/opening-composition", "{\"declaredTotal\":800000,\"idempotencyKey\":\"cor05-comp-01\"}");
        assertThat(comp.status()).as(comp.body().toString()).isEqualTo(200);
        assertThat(bd(comp.body().get("installmentCapital"))).isEqualByComparingTo("300000");
        assertThat(bd(comp.body().get("revolvingBalance"))).isEqualByComparingTo("500000");
        var s = httpGet(fx.admin(), base(a, card) + "/summary").body();
        BigDecimal revolving = bd(s.get("used").get("components").get("revolvingLiability"));
        BigDecimal capital = bd(s.get("used").get("components").get("installmentCapital"));
        assertThat(capital.signum()).isGreaterThan(0);
        assertThat(bd(s.get("used").get("amount"))).isEqualByComparingTo(revolving.add(capital));      // counted once
    }
}
