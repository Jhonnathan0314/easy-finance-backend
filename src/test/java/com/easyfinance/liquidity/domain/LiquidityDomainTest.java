package com.easyfinance.liquidity.domain;

import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.liquidity.domain.ReconciliationRules.MovementKey;
import com.easyfinance.liquidity.domain.TransferRules.TransferKind;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static com.easyfinance.liquidity.domain.FinancialAccountKind.BANK_ACCOUNT;
import static com.easyfinance.liquidity.domain.FinancialAccountKind.CASH;
import static com.easyfinance.liquidity.domain.FinancialAccountKind.CREDIT_CARD;
import static com.easyfinance.liquidity.domain.FinancialAccountKind.DIGITAL_WALLET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-08 domain rules: balance math (R1), transfer kind derivation (R3), links, reconciliation (R8) and the withdrawal heuristic. Pure, no Spring. */
class LiquidityDomainTest {

    private static BigDecimal n(String s) {
        return new BigDecimal(s);
    }

    private static void assertCode(Runnable r, String code) {
        assertThatThrownBy(r::run).isInstanceOf(BusinessRuleViolationException.class).extracting(e -> ((BusinessRuleViolationException) e).code()).isEqualTo(code);
    }

    // ------------------------------------------------------------------------------------------------ kinds and transfers

    @Test
    void accountClassIsDerivedFromTheKind() {
        assertThat(CASH.isLiquid() && BANK_ACCOUNT.isLiquid() && DIGITAL_WALLET.isLiquid()).isTrue();
        assertThat(CREDIT_CARD.isLiquid()).isFalse();
        assertThat(CREDIT_CARD.accountClass()).isEqualTo("LIABILITY");
        assertThat(BANK_ACCOUNT.accountClass()).isEqualTo("LIQUID");
    }

    @Test
    void transferKindIsDerivedNeverChosen() {
        assertThat(TransferRules.derive(BANK_ACCOUNT, CASH)).isEqualTo(new TransferRules.Derived(TransferKind.ASSET_TRANSFER, "CASH_WITHDRAWAL"));
        assertThat(TransferRules.derive(DIGITAL_WALLET, CASH).subtype()).isEqualTo("CASH_WITHDRAWAL");
        assertThat(TransferRules.derive(CASH, BANK_ACCOUNT)).isEqualTo(new TransferRules.Derived(TransferKind.ASSET_TRANSFER, null));
        assertThat(TransferRules.derive(BANK_ACCOUNT, DIGITAL_WALLET).kind()).isEqualTo(TransferKind.ASSET_TRANSFER);
        assertThat(TransferRules.derive(BANK_ACCOUNT, CREDIT_CARD)).isEqualTo(new TransferRules.Derived(TransferKind.LIABILITY_PAYMENT, null));
        assertThat(TransferRules.derive(CASH, CREDIT_CARD).kind()).isEqualTo(TransferKind.LIABILITY_PAYMENT);
        // the source is always liquid: money does not leave a credit card
        for (FinancialAccountKind to : FinancialAccountKind.values()) {
            assertCode(() -> TransferRules.derive(CREDIT_CARD, to), "TRANSFER_SOURCE_NOT_LIQUID");
        }
    }

    // ------------------------------------------------------------------------------------------------ links

    @Test
    void paymentMethodTypesOnlyLinkToTheirKinds() {
        assertThat(LinkRules.compatible("CASH", CASH)).isTrue();
        assertThat(LinkRules.compatible("CASH", BANK_ACCOUNT)).isFalse();
        assertThat(LinkRules.compatible("DEBIT_CARD", BANK_ACCOUNT)).isTrue();
        assertThat(LinkRules.compatible("DEBIT_CARD", DIGITAL_WALLET)).isTrue();
        assertThat(LinkRules.compatible("DEBIT_CARD", CREDIT_CARD)).isFalse();
        assertThat(LinkRules.compatible("CREDIT_CARD", CREDIT_CARD)).isTrue();
        assertThat(LinkRules.compatible("CREDIT_CARD", BANK_ACCOUNT)).isFalse();
        assertThat(LinkRules.compatible("DIGITAL_WALLET", DIGITAL_WALLET)).isTrue();
        assertThat(LinkRules.compatible("OTHER", CASH)).isTrue();
        assertThat(LinkRules.compatible("OTHER", CREDIT_CARD)).isFalse();
        assertCode(() -> LinkRules.requireCompatible("CASH", CREDIT_CARD), "PAYMENT_METHOD_KIND_MISMATCH");
    }

    @Test
    void relinkPlanNeverRewritesThePast() {
        LocalDate today = LocalDate.of(2026, 12, 20);
        LocalDate from = LocalDate.of(2026, 12, 15);
        assertThat(LinkRules.plan(null, null, 7L, null, today)).isEqualTo(LinkRules.Action.CREATE_FIRST);
        assertThat(LinkRules.plan(5L, from, 5L, null, today)).isEqualTo(LinkRules.Action.NO_CHANGE);
        assertThat(LinkRules.plan(5L, from, 5L, from, from)).isEqualTo(LinkRules.Action.NO_CHANGE);
        assertThat(LinkRules.plan(5L, from, 7L, null, today)).isEqualTo(LinkRules.Action.RELINK);
        assertThat(LinkRules.plan(5L, from, 7L, today.minusDays(1), today.minusDays(1))).isEqualTo(LinkRules.Action.RELINK);
        // starting at or before the current link would rewrite how movements were already attributed
        assertCode(() -> LinkRules.plan(5L, from, 7L, from, from), "LINK_EFFECTIVE_FROM_NOT_AFTER_CURRENT");
        assertCode(() -> LinkRules.plan(5L, from, 7L, from.minusDays(3), from.minusDays(3)), "LINK_EFFECTIVE_FROM_NOT_AFTER_CURRENT");
        assertThat(LinkRules.closeDate(LocalDate.of(2026, 12, 19))).isEqualTo(LocalDate.of(2026, 12, 18));
    }

    // ------------------------------------------------------------------------------------------------ balance math

    @Test
    void liquidBalanceIsOpeningPlusInflowsMinusOutflowsAndTransfers() {
        var b = BalanceMath.liquid(n("1000000"), Map.of("INCOME", n("2000000"), "EXPENSE", n("-100000"), "DEBT_PAYMENT", n("-650000"), "TRANSFER_OUT", n("-250000"), "TRANSFER_IN", n("30000")));
        assertThat(b.inflows()).isEqualByComparingTo("2000000");
        assertThat(b.outflows()).isEqualByComparingTo("750000");
        assertThat(b.transfersIn()).isEqualByComparingTo("30000");
        assertThat(b.transfersOut()).isEqualByComparingTo("250000");
        assertThat(b.computed()).isEqualByComparingTo("2030000");
        // no movements: the balance is the opening
        assertThat(BalanceMath.liquid(n("42"), Map.of()).computed()).isEqualByComparingTo("42");
    }

    @Test
    void cardLiabilityIsOpeningPlusChargesMinusPayments() {
        var c = BalanceMath.card(n("500000"), Map.of("EXPENSE_CHARGE", n("300000"), "DEBT_PAYMENT_CHARGE", n("50000"), "CARD_PAYMENT", n("-200000")));
        assertThat(c.charges()).isEqualByComparingTo("350000");
        assertThat(c.payments()).isEqualByComparingTo("200000");
        assertThat(c.computed()).isEqualByComparingTo("650000");
    }

    @Test
    void transfersLeaveTheFinancialNetPositionUnchanged() {
        // asset transfer: bank -100, cash +100
        var bank = BalanceMath.liquid(n("1000"), Map.of("TRANSFER_OUT", n("-100")));
        var cash = BalanceMath.liquid(n("0"), Map.of("TRANSFER_IN", n("100")));
        assertThat(bank.computed().add(cash.computed())).isEqualByComparingTo("1000");
        // card payment: bank -100, debt -100 -> net (liquid - liability) unchanged
        var card = BalanceMath.card(n("500"), Map.of("CARD_PAYMENT", n("-100")));
        assertThat(bank.computed().subtract(card.computed())).isEqualByComparingTo(n("1000").subtract(n("500")));
    }

    // ------------------------------------------------------------------------------------------------ reconciliation

    @Test
    void differenceIsDeclaredMinusComputedWithoutAdjustments() {
        assertThat(ReconciliationRules.difference(n("105"), n("100"))).isEqualByComparingTo("5");
        assertThat(ReconciliationRules.difference(n("95"), n("100"))).isEqualByComparingTo("-5");
        assertThat(ReconciliationRules.statusFor(n("0.00"))).isEqualTo("MATCHED");
        assertThat(ReconciliationRules.statusFor(n("-0.01"))).isEqualTo("DIFFERENCE_OPEN");
        assertThat(ReconciliationRules.differenceAfterUnassigned(n("50000"), n("3000"))).isEqualByComparingTo("47000");
        assertThat(ReconciliationRules.requireCause("PENDING_EF09")).isEqualTo("PENDING_EF09");
        assertCode(() -> ReconciliationRules.requireCause("MAGIC"), "RECONCILIATION_CAUSE_INVALID");
        assertCode(() -> ReconciliationRules.requireCause(null), "RECONCILIATION_CAUSE_INVALID");
    }

    @Test
    void movementsHashDetectsAnyChangeAndIgnoresRowOrder() {
        LocalDate open = LocalDate.of(2026, 12, 14);
        LocalDate asOf = LocalDate.of(2026, 12, 20);
        var m1 = new MovementKey(LocalDate.of(2026, 12, 16), "INCOME", 1, n("100"));
        var m2 = new MovementKey(LocalDate.of(2026, 12, 17), "EXPENSE", 2, n("-40"));
        String base = ReconciliationRules.movementsHash(9, open, n("1000"), asOf, List.of(m1, m2), 0, n("0"));
        assertThat(base).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(ReconciliationRules.movementsHash(9, open, n("1000.00"), asOf, List.of(m2, m1), 0, n("0.00"))).isEqualTo(base);
        assertThat(ReconciliationRules.movementsHash(9, open, n("1000"), asOf, List.of(m1), 0, n("0"))).isNotEqualTo(base);
        assertThat(ReconciliationRules.movementsHash(9, open, n("1000"), asOf, List.of(m1, new MovementKey(m2.date(), m2.sourceType(), 2, n("-41"))), 0, n("0"))).isNotEqualTo(base);
        assertThat(ReconciliationRules.movementsHash(10, open, n("1000"), asOf, List.of(m1, m2), 0, n("0"))).as("a replaced opening balance").isNotEqualTo(base);
        assertThat(ReconciliationRules.movementsHash(9, open, n("1000"), asOf, List.of(m1, m2), 1, n("5"))).as("unassigned bucket").isNotEqualTo(base);
        String plan = ReconciliationRules.planHash(1, 2, asOf, n("1000"), n("1060"), base);
        assertThat(ReconciliationRules.planHash(1, 2, asOf, n("1000.0"), n("1060"), base)).isEqualTo(plan);
        assertThat(ReconciliationRules.planHash(1, 2, asOf, n("1001"), n("1060"), base)).isNotEqualTo(plan);
    }

    // ------------------------------------------------------------------------------------------------ data quality

    @Test
    void withdrawalHeuristicFlagsBankExpensesThatLookLikeCashWithdrawals() {
        assertThat(WithdrawalHeuristic.looksLikeWithdrawal("Retiro cajero Bancolombia", "DEBIT_CARD")).isTrue();
        assertThat(WithdrawalHeuristic.looksLikeWithdrawal("ATM withdrawal", "BANK_ACCOUNT")).isTrue();
        assertThat(WithdrawalHeuristic.looksLikeWithdrawal("Avance en efectivo", "DIGITAL_WALLET")).isTrue();
        assertThat(WithdrawalHeuristic.looksLikeWithdrawal("Retiro cajero", "CASH")).isFalse();
        assertThat(WithdrawalHeuristic.looksLikeWithdrawal("Retiro cajero", "CREDIT_CARD")).isFalse();
        assertThat(WithdrawalHeuristic.looksLikeWithdrawal("Mercado", "DEBIT_CARD")).isFalse();
        assertThat(WithdrawalHeuristic.looksLikeWithdrawal(null, "DEBIT_CARD")).isFalse();
    }
}
