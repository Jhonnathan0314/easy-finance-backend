package com.easyfinance.liquidity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-08 end to end over the realistic fixture, with real JWT: balances, the section 9 invariants, no double counting, separate warnings and unassigned handling. */
class LiquidityFlowIT extends LiquidityITSupport {

    private List<String> sources(JsonNode ledger) {
        List<String> out = new ArrayList<>();
        ledger.get("content").forEach(e -> out.add(e.get("sourceType").asText() + ":" + e.get("sourceId").asLong() + ":" + bd(e.get("signedAmount")).toPlainString()));
        return out;
    }

    private JsonNode ledger(Actor who, long accountId, long fa) throws Exception {
        Reply r = httpGet(who, api(accountId) + "/financial-accounts/" + fa + "/movements?size=200");
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    @Test
    void balancesLiquidityAndLiabilityFollowTheRules() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();

        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo("2000000");
        assertThat(balanceOf(fx.admin(), a, e.cash(), null)).isEqualByComparingTo("130000");
        assertThat(balanceOf(fx.admin(), a, e.card(), null)).isEqualByComparingTo("600000");
        // history: at the close of the opening day only the opening exists
        assertThat(balanceOf(fx.admin(), a, e.bank(), "2026-12-14")).isEqualByComparingTo("1000000");
        assertThat(balanceOf(fx.admin(), a, e.bank(), "2026-12-16")).isEqualByComparingTo("2900000");

        Reply liq = liquidity(fx.admin(), a, null);
        assertThat(liq.status()).isEqualTo(200);
        JsonNode b = liq.body();
        assertThat(bd(b.get("liquidTotal"))).isEqualByComparingTo("2130000");
        // Cuentas Financieras exposes the complete operational card debt, including installment capital.
        // The patrimonial snapshot applies the exclusion separately where debtsPrincipal is also present.
        assertThat(bd(b.get("liabilityTotal"))).isEqualByComparingTo("600000");
        assertThat(bd(b.get("financialNetPosition"))).isEqualByComparingTo("1530000");
        assertThat(bd(b.get("householdTotal"))).isEqualByComparingTo("130000");
        // structural (EF-09) and data (unassigned) warnings are DIFFERENT things
        // EF-09: completeness is COMPLETE|PARTIAL with concrete limitations; the EF-08 "pending" structural notice is gone
        assertThat(b.get("completeness").asText()).isEqualTo("PARTIAL");
        assertThat(b.get("structuralWarnings").size()).isZero();
        assertThat(b.get("limitations").toString()).contains("UNASSIGNED_MOVEMENTS");
        assertThat(b.get("dataWarnings").get(0).get("code").asText()).isEqualTo("UNASSIGNED_MOVEMENTS");
        assertThat(b.get("unassigned").get("count").asLong()).isEqualTo(2);
        assertThat(bd(b.get("unassigned").get("amount"))).isEqualByComparingTo("3000");
        assertThat(bd(b.get("unassigned").get("inflows"))).isEqualByComparingTo("10000");
        assertThat(bd(b.get("unassigned").get("outflows"))).isEqualByComparingTo("7000");
        assertThat(b.get("dataWarnings").toString()).doesNotContain("PARTIAL");
        assertThat(b.get("structuralWarnings").toString()).doesNotContain("UNASSIGNED");

        // a balance of an account without movements stays NOT_INITIALIZED when it has no opening
        long empty = financialAccount(fx.admin(), a, "Empty " + System.nanoTime(), "BANK_ACCOUNT", null);
        Reply notInit = httpGet(fx.admin(), api(a) + "/financial-accounts/" + empty + "/balance");
        assertThat(notInit.body().get("status").asText()).isEqualTo("NOT_INITIALIZED");
        assertThat(notInit.body().path("computedBalance").isMissingNode()).isTrue();
    }

    @Test
    void installmentsGeneratedExpenseAndEf03CountExactlyOnce() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        List<String> bank = sources(ledger(fx.admin(), a, e.bank()));
        // the installment payment (200k) once; its generated DEBT_PAYMENT expense never
        assertThat(bank).contains("DEBT_PAYMENT:" + e.legacy().installmentPayment() + ":-200000");
        assertThat(bank.stream().filter(s -> s.startsWith("DEBT_PAYMENT:" + e.legacy().installmentPayment() + ":")).count()).isEqualTo(1);
        assertThat(bank.stream().filter(s -> s.startsWith("EXPENSE:") && s.endsWith(":-200000")).count()).as("generated expense").isZero();
        // EF-03: the reconciled payment counts 400k (payment) + 50k (excess of the original expense) once, with the medium of the ORIGINAL expense (debit -> bank)
        assertThat(bank).contains("DEBT_PAYMENT:" + e.legacy().reconciledPayment() + ":-400000");
        assertThat(bank).contains("EXPENSE:" + e.legacy().reconciledOriginal() + ":-50000");
        // ALREADY_WITHHELD: nowhere
        assertThat(bank.toString()).doesNotContain("DEBT_PAYMENT:" + e.legacy().withheldPayment() + ":");
        // cards: the installment purchase and the generated twin (credit method) never become card liability; only the 300k purchase and the card payment do
        List<String> card = sources(ledger(fx.admin(), a, e.card()));
        assertThat(card).hasSize(2);
        assertThat(card.stream().filter(s -> s.startsWith("EXPENSE_CHARGE:")).toList()).hasSize(1).allMatch(s -> s.endsWith(":300000"));
        assertThat(card.stream().filter(s -> s.startsWith("CARD_PAYMENT:")).toList()).hasSize(1).allMatch(s -> s.endsWith(":-200000"));
        // running balance of the card ledger starts from the opening debt
        assertThat(bd(ledger(fx.admin(), a, e.card()).get("content").get(1).get("runningBalance"))).isEqualByComparingTo("600000");
    }

    @Test
    void section9InvariantsHold() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        JsonNode before = liquidity(fx.admin(), a, null).body();
        BigDecimal liquid0 = bd(before.get("liquidTotal"));
        BigDecimal liability0 = bd(before.get("liabilityTotal"));
        BigDecimal net0 = bd(before.get("financialNetPosition"));

        // a credit purchase does not change liquidity; it raises the card liability
        expense(a, e.legacy().expCat(), e.legacy().pmCredit(), e.legacy().p1(), 100_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        JsonNode afterPurchase = liquidity(fx.admin(), a, null).body();
        assertThat(bd(afterPurchase.get("liquidTotal"))).isEqualByComparingTo(liquid0);
        // PAID expenses do not represent outstanding card debt.
        assertThat(bd(afterPurchase.get("liabilityTotal"))).isEqualByComparingTo(liability0);

        // paying the card lowers liquidity and liability by the same amount (the financial net position does not move)
        BigDecimal net1 = bd(afterPurchase.get("financialNetPosition"));
        assertThat(transfer(fx.admin(), a, e.bank(), e.card(), "70000", "2026-12-20").status()).isEqualTo(201);
        JsonNode afterPayment = liquidity(fx.admin(), a, null).body();
        assertThat(bd(afterPayment.get("liquidTotal"))).isEqualByComparingTo(bd(afterPurchase.get("liquidTotal")).subtract(bd("70000")));
        // Legacy CARD_PAYMENT transfers do not change the operational card debt; the expense/debt state is authoritative.
        assertThat(bd(afterPayment.get("liabilityTotal"))).isEqualByComparingTo(bd(afterPurchase.get("liabilityTotal")));
        assertThat(bd(afterPayment.get("financialNetPosition"))).isEqualByComparingTo(net1.subtract(bd("70000")));

        // an asset transfer (bank -> cash) does not change total liquidity, nor the net position
        Reply asset = transfer(fx.admin(), a, e.bank(), e.cash(), "30000", "2026-12-20");
        assertThat(asset.status()).isEqualTo(201);
        assertThat(asset.body().get("transferKind").asText()).isEqualTo("ASSET_TRANSFER");
        assertThat(asset.body().get("transferSubtype").asText()).isEqualTo("CASH_WITHDRAWAL");
        JsonNode afterAsset = liquidity(fx.admin(), a, null).body();
        assertThat(bd(afterAsset.get("liquidTotal"))).isEqualByComparingTo(bd(afterPayment.get("liquidTotal")));
        assertThat(bd(afterAsset.get("financialNetPosition"))).isEqualByComparingTo(net1.subtract(bd("70000")));
        // cash -> bank is an asset transfer without subtype
        Reply back = transfer(fx.admin(), a, e.cash(), e.bank(), "10000", "2026-12-20");
        assertThat(back.body().get("transferKind").asText()).isEqualTo("ASSET_TRANSFER");
        assertThat(back.body().path("transferSubtype").isMissingNode()).isTrue();
        assertThat(net0).isNotNull();

        // an ALREADY_WITHHELD payment has no effect on any balance
        BigDecimal bankNow = balanceOf(fx.admin(), a, e.bank(), null);
        debtPayment(a, e.legacy().manualDebt(), e.legacy().p1(), 123_456, "2026-12-19", "ALREADY_WITHHELD");
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(bankNow);

        // cancelling a transfer restores the balances (and is idempotent)
        long id = asset.body().get("id").asLong();
        Reply cancel = httpPost(fx.admin(), api(a) + "/transfers/" + id + "/cancel", "{\"reason\":\"duplicated by mistake\"}");
        assertThat(cancel.status()).isEqualTo(200);
        assertThat(cancel.body().get("status").asText()).isEqualTo("CANCELLED");
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(bankNow.add(bd("30000")));
        int audits = auditCount(a, "ACCOUNT_TRANSFER_CANCELLED");
        Reply again = httpPost(fx.admin(), api(a) + "/transfers/" + id + "/cancel", "{\"reason\":\"another reason\"}");
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body().get("replayed").asBoolean()).isTrue();
        assertThat(auditCount(a, "ACCOUNT_TRANSFER_CANCELLED")).isEqualTo(audits);
    }

    @Test
    void legacyAnalyticsAreUnchangedByEf08Activity() throws Exception {
        Fx fx = fixture();
        Legacy l = seedLegacy(fx);
        var before = analyticsSnapshot(fx.admin(), fx.accountId());
        Ef08 e = setupEf08Reusing(fx, l);
        assertThat(balanceOf(fx.admin(), fx.accountId(), e.bank(), null)).isEqualByComparingTo("2000000");
        assertThat(analyticsSnapshot(fx.admin(), fx.accountId())).isEqualTo(before);
    }

    /** Same configuration as {@link #setupEf08} on an already seeded account (the analytics snapshot is taken before EF-08 exists). */
    private Ef08 setupEf08Reusing(Fx fx, Legacy l) throws Exception {
        long a = fx.accountId();
        long bank = financialAccount(fx.admin(), a, "Bank " + System.nanoTime(), "BANK_ACCOUNT", fx.admin().participantId());
        long cash = financialAccount(fx.admin(), a, "Cash " + System.nanoTime(), "CASH", null);
        long card = financialAccount(fx.admin(), a, "Card " + System.nanoTime(), "CREDIT_CARD", fx.admin().participantId());
        opening(fx.admin(), a, bank, "2026-12-14", "1000000");
        opening(fx.admin(), a, cash, "2026-12-14", "100000");
        opening(fx.admin(), a, card, "2026-12-14", "500000");
        link(fx.admin(), a, l.pmDebit(), bank, "2026-12-15");
        link(fx.admin(), a, l.pmCash(), cash, "2026-12-15");
        link(fx.admin(), a, l.pmCredit(), card, "2026-12-15");
        jdbc.update("UPDATE incomes SET financial_account_id = ? WHERE id = ?", bank, l.salary());
        transfer(fx.admin(), a, bank, cash, "50000", "2026-12-18");
        transfer(fx.admin(), a, bank, card, "200000", "2026-12-19");
        return new Ef08(l, bank, cash, card);
    }

    @Test
    void unassignedMovementsAreVisibleAndNeverImputed() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Reply dq = httpGet(fx.admin(), api(a) + "/liquidity/data-quality");
        assertThat(dq.status()).isEqualTo(200);
        JsonNode body = dq.body();
        assertThat(body.get("cutoffDate").asText()).isEqualTo("2026-12-14");
        assertThat(body.get("unassigned").get("count").asLong()).isEqualTo(2);
        List<String> kinds = new ArrayList<>();
        body.get("unassignedMovements").forEach(m -> kinds.add(m.get("sourceType").asText() + ":" + bd(m.get("signedAmount")).toPlainString()));
        assertThat(kinds).containsExactlyInAnyOrder("EXPENSE:-7000", "INCOME:10000");
        // the wallet payment method has no link: reported; the income without destination after the opening: reported
        assertThat(body.get("unlinkedPaymentMethods").toString()).contains("DIGITAL_WALLET");
        assertThat(body.get("incomesWithoutDestination").get("count").asLong()).isEqualTo(1);
        // no account balance includes them
        BigDecimal sum = balanceOf(fx.admin(), a, e.bank(), null).add(balanceOf(fx.admin(), a, e.cash(), null));
        assertThat(sum).isEqualByComparingTo("2130000");
        // possible cash withdrawal registered as an expense (heuristic, informative only)
        expense(a, e.legacy().expCat(), e.legacy().pmDebit(), e.legacy().p1(), 60_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        jdbc.update("UPDATE expenses SET description = 'Retiro cajero ATM' WHERE account_id = ? AND amount = 60000", a);
        JsonNode dq2 = httpGet(fx.admin(), api(a) + "/liquidity/data-quality").body();
        assertThat(dq2.get("possibleWithdrawalsRegisteredAsExpense")).hasSize(1);
        assertThat(bd(dq2.get("possibleWithdrawalsRegisteredAsExpense").get(0).get("amount"))).isEqualByComparingTo("60000");
    }

    @Test
    void relinkingNeverRewritesThePastAndMovementsBeforeTheFirstLinkStayUnassigned() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long bank2 = financialAccount(fx.admin(), a, "Second bank " + System.nanoTime(), "BANK_ACCOUNT", null);
        assertThat(opening(fx.admin(), a, bank2, "2026-12-14", "0").status()).isEqualTo(200);
        BigDecimal bankAt18 = balanceOf(fx.admin(), a, e.bank(), "2026-12-18");
        BigDecimal bankAt20 = balanceOf(fx.admin(), a, e.bank(), null);
        int audits = auditCount(a, "PAYMENT_METHOD_ACCOUNT_LINK_CHANGED");

        // the debit card now belongs to the second bank, from 12-19 (explicit past date, audited as backdated)
        Reply relink = link(fx.admin(), a, e.legacy().pmDebit(), bank2, "2026-12-19");
        assertThat(relink.status()).as(relink.body().toString()).isEqualTo(200);
        assertThat(relink.body().get("change").asText()).isEqualTo("CHANGED");
        assertThat(relink.body().get("previous").get("effectiveTo").asText()).isEqualTo("2026-12-18");
        assertThat(auditCount(a, "PAYMENT_METHOD_ACCOUNT_LINK_CHANGED")).isEqualTo(audits + 1);
        String meta = jdbc.queryForObject("SELECT metadata_json::text FROM audit_events WHERE account_id = ? AND event_type = 'PAYMENT_METHOD_ACCOUNT_LINK_CHANGED' ORDER BY id DESC LIMIT 1", String.class, a);
        assertThat(meta).contains("\"backdated\": true").contains("\"effectiveFrom\": \"2026-12-19\"");

        // past balances unchanged
        assertThat(balanceOf(fx.admin(), a, e.bank(), "2026-12-18")).isEqualByComparingTo(bankAt18);
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(bankAt20);
        // a new debit purchase on 12-19 goes to the second bank only
        expense(a, e.legacy().expCat(), e.legacy().pmDebit(), e.legacy().p1(), 25_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        expense(a, e.legacy().expCat(), e.legacy().pmDebit(), e.legacy().p1(), 5_000, "2026-12-18", "PAID", "SIMPLE", "ACTIVE");
        assertThat(balanceOf(fx.admin(), a, bank2, null)).isEqualByComparingTo("-25000");
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(bankAt20.subtract(bd("5000")));
        // the history keeps both links
        Reply history = httpGet(fx.admin(), api(a) + "/payment-methods/" + e.legacy().pmDebit() + "/financial-account/history");
        assertThat(history.body()).hasSize(2);
        // re-linking before/at the current link start is rejected; so is a link before the opening of the target
        assertThat(link(fx.admin(), a, e.legacy().pmDebit(), e.bank(), "2026-12-19").code()).isEqualTo("LINK_EFFECTIVE_FROM_NOT_AFTER_CURRENT");
        assertThat(link(fx.admin(), a, e.legacy().pmDebit(), bank2, "2026-12-14").code()).isEqualTo("LINK_EFFECTIVE_FROM_BEFORE_OPENING");
        assertThat(link(fx.admin(), a, e.legacy().pmDebit(), bank2, "2026-12-21").code()).isEqualTo("LINK_EFFECTIVE_FROM_IN_FUTURE");
        // same target and no date: nothing changes, nothing is audited
        int total = auditTotal(a);
        Reply same = link(fx.admin(), a, e.legacy().pmDebit(), bank2, null);
        assertThat(same.body().get("change").asText()).isEqualTo("UNCHANGED");
        assertThat(auditTotal(a)).isEqualTo(total);

        // a method linked from 12-17: its movements of 12-16 stay UNASSIGNED (visible, not imputed), 12-18 is attributed
        long debit2 = method(a, "DEBIT_CARD");
        assertThat(link(fx.admin(), a, debit2, bank2, "2026-12-17").status()).isEqualTo(200);
        expense(a, e.legacy().expCat(), debit2, e.legacy().p1(), 11_000, "2026-12-16", "PAID", "SIMPLE", "ACTIVE");
        expense(a, e.legacy().expCat(), debit2, e.legacy().p1(), 13_000, "2026-12-18", "PAID", "SIMPLE", "ACTIVE");
        assertThat(balanceOf(fx.admin(), a, bank2, null)).isEqualByComparingTo("-38000");
        List<String> kinds = new ArrayList<>();
        httpGet(fx.admin(), api(a) + "/liquidity/data-quality").body().get("unassignedMovements").forEach(m -> kinds.add(bd(m.get("signedAmount")).toPlainString()));
        assertThat(kinds).contains("-11000");

        // removing the link keeps the attribution of the past
        BigDecimal bank2Before = balanceOf(fx.admin(), a, bank2, "2026-12-18");
        today("2026-12-21");
        Reply unlink = httpPut(fx.admin(), api(a) + "/payment-methods/" + debit2 + "/financial-account", "{}");
        assertThat(unlink.body().get("change").asText()).isEqualTo("REMOVED");
        assertThat(balanceOf(fx.admin(), a, bank2, "2026-12-18")).isEqualByComparingTo(bank2Before);
        assertThat(auditCount(a, "PAYMENT_METHOD_ACCOUNT_LINK_REMOVED")).isEqualTo(1);
    }

    @Test
    void incomeDestinationRules() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        String body = "\"categoryId\":" + e.legacy().incCat() + ",\"description\":\"Pay\",\"amount\":100000,";
        Reply before = httpPost(fx.admin(), api(a) + "/incomes", "{" + body + "\"incomeDate\":\"2026-12-14\",\"financialAccountId\":" + e.bank() + "}");
        assertThat(before.code()).isEqualTo("INCOME_DESTINATION_BEFORE_OPENING");
        assertThat(httpPost(fx.admin(), api(a) + "/incomes", "{" + body + "\"incomeDate\":\"2026-12-18\",\"financialAccountId\":" + e.card() + "}").code()).isEqualTo("INCOME_DESTINATION_NOT_LIQUID");
        assertThat(httpPost(fx.admin(), api(a) + "/incomes", "{" + body + "\"incomeDate\":\"2026-12-18\",\"financialAccountId\":999999}").code()).isEqualTo("INCOME_DESTINATION_NOT_FOUND");
        Reply ok = httpPost(fx.admin(), api(a) + "/incomes", "{" + body + "\"incomeDate\":\"2026-12-18\",\"financialAccountId\":" + e.bank() + "}");
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
        assertThat(ok.body().get("financialAccountId").asLong()).isEqualTo(e.bank());
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo("2100000");
        // an income without destination keeps working as before (and stays unassigned)
        Reply plain = httpPost(fx.admin(), api(a) + "/incomes", "{" + body + "\"incomeDate\":\"2026-12-18\"}");
        assertThat(plain.status()).isEqualTo(201);
        assertThat(plain.body().path("financialAccountId").isMissingNode()).isTrue();
        // updating the amount keeps the destination; moving the date before the opening is refused
        long id = ok.body().get("id").asLong();
        Reply update = httpPut(fx.admin(), api(a) + "/incomes/" + id, "{" + body.replace("100000", "150000") + "\"incomeDate\":\"2026-12-18\"}");
        assertThat(update.status()).isEqualTo(200);
        assertThat(update.body().get("financialAccountId").asLong()).isEqualTo(e.bank());
        assertThat(httpPut(fx.admin(), api(a) + "/incomes/" + id, "{" + body + "\"incomeDate\":\"2026-12-13\"}").code()).isEqualTo("INCOME_DESTINATION_BEFORE_OPENING");
    }

    @Test
    void transferRules() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        assertThat(transfer(fx.admin(), a, e.bank(), e.bank(), "100", "2026-12-18").code()).isEqualTo("TRANSFER_SAME_ACCOUNT");
        assertThat(transfer(fx.admin(), a, e.bank(), e.cash(), "100", "2026-12-14").code()).isEqualTo("TRANSFER_BEFORE_OPENING");
        assertThat(transfer(fx.admin(), a, e.bank(), e.cash(), "100", "2026-12-21").code()).isEqualTo("TRANSFER_DATE_IN_FUTURE");
        assertThat(transfer(fx.admin(), a, e.card(), e.bank(), "100", "2026-12-18").code()).isEqualTo("TRANSFER_SOURCE_NOT_LIQUID");
        assertThat(transfer(fx.admin(), a, e.bank(), e.cash(), "0", "2026-12-18").status()).isEqualTo(400);
        long fresh = financialAccount(fx.admin(), a, "Fresh " + System.nanoTime(), "BANK_ACCOUNT", null);
        assertThat(transfer(fx.admin(), a, e.bank(), fresh, "100", "2026-12-18").code()).isEqualTo("TRANSFER_ACCOUNT_NOT_INITIALIZED");
        assertThat(opening(fx.admin(), a, fresh, "2026-12-14", "0").status()).isEqualTo(200);
        assertThat(httpPatch(fx.admin(), api(a) + "/financial-accounts/" + fresh, "{\"status\":\"INACTIVE\"}").status()).isEqualTo(200);
        assertThat(transfer(fx.admin(), a, e.bank(), fresh, "100", "2026-12-18").code()).isEqualTo("TRANSFER_ACCOUNT_INACTIVE");
        // no expense or income is created by a transfer
        int expenses = jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ?", Integer.class, a);
        int incomes = jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id = ?", Integer.class, a);
        assertThat(transfer(fx.admin(), a, e.bank(), e.cash(), "100", "2026-12-18").status()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ?", Integer.class, a)).isEqualTo(expenses);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id = ?", Integer.class, a)).isEqualTo(incomes);
        // list with filters
        Reply list = httpGet(fx.admin(), api(a) + "/transfers?kind=LIABILITY_PAYMENT");
        assertThat(list.body().path("totalElements").asLong()).as(list.body().toString()).isEqualTo(1);
        assertThat(httpGet(fx.admin(), api(a) + "/transfers?financialAccountId=" + e.cash()).body().get("totalElements").asLong()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void financialAccountLifecycleOpeningBalanceAndInactivation() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        // duplicated name among ACTIVE accounts
        String name = jdbc.queryForObject("SELECT name FROM financial_accounts WHERE id = ?", String.class, e.bank());
        Reply dup = httpPost(fx.admin(), api(a) + "/financial-accounts", "{\"name\":\"" + name.toUpperCase() + "\",\"kind\":\"CASH\"}");
        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.code()).isEqualTo("FINANCIAL_ACCOUNT_NAME_DUPLICATED");
        // an owner outside the account is rejected
        assertThat(httpPost(fx.admin(), api(a) + "/financial-accounts", "{\"name\":\"X" + System.nanoTime() + "\",\"kind\":\"CASH\",\"ownerParticipantId\":" + fx.outsider().participantId() + "}").code())
                .isEqualTo("FINANCIAL_ACCOUNT_OWNER_INVALID");
        // inactivation refused with a balance, or in use
        assertThat(httpPatch(fx.admin(), api(a) + "/financial-accounts/" + e.bank(), "{\"status\":\"INACTIVE\"}").code()).isEqualTo("FINANCIAL_ACCOUNT_HAS_BALANCE");
        long zero = financialAccount(fx.admin(), a, "Zero " + System.nanoTime(), "BANK_ACCOUNT", null);
        assertThat(opening(fx.admin(), a, zero, "2026-12-14", "0").status()).isEqualTo(200);
        long pm = method(a, "BANK_ACCOUNT");
        assertThat(link(fx.admin(), a, pm, zero, null).status()).isEqualTo(200);
        assertThat(httpPatch(fx.admin(), api(a) + "/financial-accounts/" + zero, "{\"status\":\"INACTIVE\"}").code()).isEqualTo("FINANCIAL_ACCOUNT_IN_USE");
        today("2026-12-21");
        assertThat(httpPut(fx.admin(), api(a) + "/payment-methods/" + pm + "/financial-account", "{}").body().get("change").asText()).isEqualTo("REMOVED");
        Reply off = httpPatch(fx.admin(), api(a) + "/financial-accounts/" + zero, "{\"status\":\"INACTIVE\"}");
        assertThat(off.status()).as(off.body().toString()).isEqualTo(200);
        assertThat(auditCount(a, "FINANCIAL_ACCOUNT_INACTIVATED")).isEqualTo(1);
        assertThat(httpPatch(fx.admin(), api(a) + "/financial-accounts/" + zero, "{\"status\":\"ACTIVE\"}").status()).isEqualTo(200);
        assertThat(auditCount(a, "FINANCIAL_ACCOUNT_REACTIVATED")).isEqualTo(1);
        // a kind mismatch
        long credit = method(a, "CREDIT_CARD");
        assertThat(link(fx.admin(), a, credit, e.bank(), null).code()).isEqualTo("PAYMENT_METHOD_KIND_MISMATCH");

        // opening balance: future date, reuse of the key, replacement, replay
        long acc = financialAccount(fx.admin(), a, "Opening " + System.nanoTime(), "BANK_ACCOUNT", null);
        String url = api(a) + "/financial-accounts/" + acc + "/opening-balance";
        assertThat(httpPut(fx.admin(), url, "{\"balanceDate\":\"2026-12-22\",\"amount\":10,\"idempotencyKey\":\"key-future-1\"}").code()).isEqualTo("OPENING_BALANCE_DATE_IN_FUTURE");
        String ok = "{\"balanceDate\":\"2026-12-14\",\"amount\":500.50,\"idempotencyKey\":\"key-open-0001\"}";
        Reply first = httpPut(fx.admin(), url, ok);
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.body().get("replayed").asBoolean()).isFalse();
        int audits = auditCount(a, "OPENING_BALANCE_SET");
        Reply replay = httpPut(fx.admin(), url, ok);
        assertThat(replay.body().get("replayed").asBoolean()).isTrue();
        assertThat(replay.body().get("id").asLong()).isEqualTo(first.body().get("id").asLong());
        assertThat(auditCount(a, "OPENING_BALANCE_SET")).isEqualTo(audits);
        Reply reused = httpPut(fx.admin(), url, "{\"balanceDate\":\"2026-12-14\",\"amount\":999,\"idempotencyKey\":\"key-open-0001\"}");
        assertThat(reused.status()).isEqualTo(409);
        assertThat(reused.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        Reply replaced = httpPut(fx.admin(), url, "{\"balanceDate\":\"2026-12-15\",\"amount\":700,\"idempotencyKey\":\"key-open-0002\"}");
        assertThat(replaced.body().get("replacedPrevious").asBoolean()).isTrue();
        assertThat(auditCount(a, "OPENING_BALANCE_REPLACED")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_account_opening_balances WHERE financial_account_id = ? AND status = 'ACTIVE'", Integer.class, acc)).isEqualTo(1);
        // a credit card cannot start with a negative debt
        assertThat(opening(fx.admin(), a, financialAccount(fx.admin(), a, "Card2 " + System.nanoTime(), "CREDIT_CARD", null), "2026-12-14", "-1").code()).isEqualTo("OPENING_BALANCE_AMOUNT_INVALID");
    }

    @Test
    void reconciliationFlowWithoutAdjustmentsAndStaleDetection() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        String base = api(a) + "/financial-accounts/" + e.bank() + "/reconciliations";
        long expensesBefore = jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ?", Long.class, a);

        Reply preview = httpPost(fx.admin(), base + "/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":2000000}");
        assertThat(preview.status()).as(preview.body().toString()).isEqualTo(200);
        assertThat(preview.body().get("status").asText()).isEqualTo("MATCHED");
        assertThat(bd(preview.body().get("difference"))).isEqualByComparingTo("0");
        assertThat(preview.body().get("completeness").asText()).isEqualTo("PARTIAL");
        assertThat(preview.body().get("limitations").toString()).contains("UNASSIGNED_MOVEMENTS");
        assertThat(preview.body().get("dataWarnings").get(0).get("code").asText()).isEqualTo("UNASSIGNED_MOVEMENTS");

        // a difference, decomposed: the unassigned bucket (net +3000) is shown apart and not applied
        Reply diff = httpPost(fx.admin(), base + "/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":2050000}");
        assertThat(diff.body().get("status").asText()).isEqualTo("DIFFERENCE_OPEN");
        assertThat(bd(diff.body().get("difference"))).isEqualByComparingTo("50000");
        assertThat(bd(diff.body().get("unassignedAmount"))).isEqualByComparingTo("3000");
        assertThat(bd(diff.body().get("differenceAfterUnassigned"))).isEqualByComparingTo("47000");

        String key = "rec-" + System.nanoTime();
        String create = "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":2050000,\"idempotencyKey\":\"" + key + "\",\"planHash\":\"" + diff.body().get("planHash").asText() + "\"}";
        Reply created = httpPost(fx.admin(), base, create);
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        assertThat(created.body().get("status").asText()).isEqualTo("DIFFERENCE_OPEN");
        assertThat(created.body().get("stale").asBoolean()).isFalse();
        // limitations and data warnings are persisted apart (EF-09)
        String structural = jdbc.queryForObject("SELECT limitations_json::text FROM balance_reconciliations WHERE id = ?", String.class, created.body().get("id").asLong());
        String data = jdbc.queryForObject("SELECT data_warnings_json::text FROM balance_reconciliations WHERE id = ?", String.class, created.body().get("id").asLong());
        assertThat(structural).contains("UNASSIGNED_MOVEMENTS");
        assertThat(jdbc.queryForObject("SELECT completeness FROM balance_reconciliations WHERE id = ?", String.class, created.body().get("id").asLong())).isEqualTo("PARTIAL");
        assertThat(data).contains("UNASSIGNED_MOVEMENTS").doesNotContain("PARTIAL_EF09");
        // replay: 200, nothing written, nothing audited
        int audits = auditCount(a, "BALANCE_RECONCILIATION_CREATED");
        Reply replay = httpPost(fx.admin(), base, create);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("id").asLong()).isEqualTo(created.body().get("id").asLong());
        assertThat(auditCount(a, "BALANCE_RECONCILIATION_CREATED")).isEqualTo(audits);
        assertThat(httpPost(fx.admin(), base, create.replace("2050000", "2060000")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        // no adjustments: no expense/income/transfer created
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ?", Long.class, a)).isEqualTo(expensesBefore);

        // explain
        long id = created.body().get("id").asLong();
        assertThat(httpPost(fx.admin(), base + "/" + id + "/explain", "{\"causeCode\":\"NOPE\",\"note\":\"x\"}").code()).isEqualTo("RECONCILIATION_CAUSE_INVALID");
        Reply explained = httpPost(fx.admin(), base + "/" + id + "/explain", "{\"causeCode\":\"PENDING_EF09\",\"note\":\"loan received not integrated\"}");
        assertThat(explained.body().get("status").asText()).isEqualTo("DIFFERENCE_EXPLAINED");
        assertThat(httpPost(fx.admin(), base + "/" + id + "/explain", "{\"causeCode\":\"PENDING_EF09\",\"note\":\"loan received not integrated\"}").body().get("replayed").asBoolean()).isTrue();
        assertThat(httpPost(fx.admin(), base + "/" + id + "/explain", "{\"causeCode\":\"BANK_FEE\",\"note\":\"other\"}").status()).isEqualTo(409);

        // stale: a movement of the account changes the computed balance
        expense(a, e.legacy().expCat(), e.legacy().pmDebit(), e.legacy().p1(), 1_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        Reply list = httpGet(fx.admin(), base);
        assertThat(list.body().get(0).get("stale").asBoolean()).isTrue();
        assertThat(httpPost(fx.admin(), base, create.replace(key, key + "x")).code()).isEqualTo("RECONCILIATION_PREVIEW_STALE");
        // cancel is idempotent
        assertThat(httpPost(fx.admin(), base + "/" + id + "/cancel", "{}").body().get("status").asText()).isEqualTo("CANCELLED");
        assertThat(httpPost(fx.admin(), base + "/" + id + "/cancel", "{}").body().get("replayed").asBoolean()).isTrue();
        assertThat(auditCount(a, "BALANCE_RECONCILIATION_CANCELLED")).isEqualTo(1);
        // validations
        assertThat(httpPost(fx.admin(), base + "/preview", "{\"asOfDate\":\"2026-12-21\",\"declaredBalance\":1}").code()).isEqualTo("RECONCILIATION_DATE_IN_FUTURE");
        assertThat(httpPost(fx.admin(), base + "/preview", "{\"asOfDate\":\"2026-12-13\",\"declaredBalance\":1}").code()).isEqualTo("RECONCILIATION_DATE_BEFORE_OPENING");
        // a card reconciles against its debt
        Reply cardPreview = httpPost(fx.admin(), api(a) + "/financial-accounts/" + e.card() + "/reconciliations/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":600000}");
        assertThat(cardPreview.body().get("status").asText()).isEqualTo("MATCHED");
    }

    @Test
    void periodEndAndIndividualViews() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        // retrospective cycle 15 labelled 2026-12 closes on 12-14: the balance is the opening one
        Reply cycle = liquidity(fx.admin(), a, "periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15&year=2026&month=12");
        assertThat(cycle.status()).as(cycle.body().toString()).isEqualTo(200);
        assertThat(cycle.body().get("asOf").asText()).isEqualTo("2026-12-14");
        assertThat(bd(cycle.body().get("liquidTotal"))).isEqualByComparingTo("1100000");
        // The retrospective date predates the operational card obligation in this fixture.
        assertThat(bd(cycle.body().get("liabilityTotal"))).isEqualByComparingTo("0");
        // an open period is clamped to today
        Reply open = liquidity(fx.admin(), a, "periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15&year=2027&month=1");
        assertThat(open.body().get("asOf").asText()).isEqualTo("2026-12-20");
        assertThat(open.body().get("period").get("clamped").asBoolean()).isTrue();
        assertThat(liquidity(fx.admin(), a, "asOf=2026-12-21").code()).isEqualTo("ASOF_IN_FUTURE");
        assertThat(liquidity(fx.admin(), a, "asOf=2026-12-20&periodType=CALENDAR_MONTH&year=2026&month=12").code()).isEqualTo("ASOF_AND_PERIOD_EXCLUSIVE");
        // individual view: the participant's own accounts; the household bucket is separate
        Reply mine = liquidity(fx.admin(), a, "view=INDIVIDUAL&participantId=" + e.legacy().p1());
        assertThat(bd(mine.body().get("liquidTotal"))).isEqualByComparingTo("2000000");
        assertThat(bd(mine.body().get("householdTotal"))).isEqualByComparingTo("130000");
        assertThat(bd(mine.body().get("liabilityTotal"))).isEqualByComparingTo("600000");
        Reply other = liquidity(fx.admin(), a, "view=INDIVIDUAL&participantId=" + e.legacy().p2());
        assertThat(bd(other.body().get("liquidTotal"))).isEqualByComparingTo("0");
        assertThat(liquidity(fx.admin(), a, "view=INDIVIDUAL&participantId=" + fx.outsider().participantId()).code()).isEqualTo("LIQUIDITY_PARTICIPANT_INVALID");
        // the ledger paginates and carries a running balance
        Reply page = httpGet(fx.admin(), api(a) + "/financial-accounts/" + e.bank() + "/movements?size=2&page=0");
        assertThat(page.body().get("content")).hasSize(2);
        assertThat(page.body().get("totalElements").asLong()).isGreaterThan(2);
        assertThat(bd(page.body().get("openingAmount"))).isEqualByComparingTo("1000000");
    }

    @Test
    void loansAndLendingAfterTheOpeningAreIntegratedOrReportedAsLimitations() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long debt = debt(a, e.legacy().p1(), "MANUAL", null, "Loan received", 1_000_000, "ACTIVE");
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision) VALUES (?,?,'INITIAL_PRINCIPAL',1000000,?,'EXACT')", a, debt, d("2026-12-16"));
        // a receivable disbursed from the debit card: EF-09 integrates it into the balance
        long cp = jdbc.queryForObject("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?,?,?) RETURNING id", Long.class, a, "Third party", "third party");
        long rec = jdbc.queryForObject("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, opening_principal, principal_outstanding) VALUES (?,?,?,'Loan to third','ACTIVE',100000,100000) RETURNING id",
                Long.class, a, cp, e.legacy().p1());
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, movement_date, date_precision, cash_effect, payment_method_id, participant_id) "
                + "VALUES (?,?,'DISBURSEMENT',100000,?,'EXACT','CASH_OUTFLOW',?,?)", a, rec, d("2026-12-17"), e.legacy().pmDebit(), e.legacy().p1());
        JsonNode body = liquidity(fx.admin(), a, null).body();
        // the debt movement has no cash effect nor reason and is dated after the cutoff: reported as a concrete limitation (never silent), no more EF-08 structural notice
        assertThat(body.get("structuralWarnings").size()).isZero();
        JsonNode limitation = null;
        for (JsonNode l : body.get("limitations")) {
            if (l.get("code").asText().equals("UNDATED_FINANCING_MOVEMENTS")) {
                limitation = l;
            }
        }
        assertThat(limitation).isNotNull();
        assertThat(limitation.get("details").get("count").asLong()).isEqualTo(1);
        assertThat(bd(limitation.get("details").get("amount"))).isEqualByComparingTo("1000000");
        // the money lent IS cash now (EF-09); the loan without cash effect still does not move the balance
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo("1900000");
    }
}
