package com.easyfinance.assets;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-12 end to end over synthetic data: asset -> ownership -> valuation -> debt link -> capitalization -> disposal (total and partial). The value is ONLY the last declared valuation x the ownership percent. */
class AssetsFlowIT extends AssetsITSupport {

    @Test
    void financingConsolidatesActiveAndPaidLinkedDebtsWithoutCreatingRecords() throws Exception {
        Base b = base();
        Actor admin = b.fx().admin();
        long asset = asset(admin, b.a(), "Casa financiada", "FAMILY", null);
        valuationOk(admin, b.a(), asset, "2026-01-01", "300000000");
        long mortgage = debt(b.a(), admin.participantId(), "MANUAL", null, "Hipoteca", 150_000_000, "ACTIVE");
        long renovationLoan = debt(b.a(), admin.participantId(), "MANUAL", null, "Adecuaciones", 20_000_000, "ACTIVE");
        long downPayment = debt(b.a(), admin.participantId(), "MANUAL", null, "Cuota inicial histórica", 5_000_000, "PAID");
        jdbc.update("UPDATE debts SET remaining_amount = ? WHERE account_id = ? AND id = ?", 149_630_000, b.a(), mortgage);
        jdbc.update("UPDATE debts SET remaining_amount = 0 WHERE account_id = ? AND id = ?", b.a(), downPayment);
        jdbc.update("UPDATE debts SET remaining_amount = ? WHERE account_id = ? AND id = ?", 20_000_000, b.a(), renovationLoan);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',?,'UNKNOWN','NONE','ACTIVE')",
                b.a(), mortgage, 150_000_000);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',?,'UNKNOWN','NONE','ACTIVE')",
                b.a(), downPayment, 5_000_000);
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, payment_date, status) VALUES (?,?,?,?,?,?,?,?,?)",
                b.a(), mortgage, admin.participantId(), "INSTALLMENT", 1_700_000, 370_000, 1_330_000, java.sql.Date.valueOf("2026-01-02"), "ACTIVE");
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, payment_date, status) VALUES (?,?,?,?,?,?,?,?,?)",
                b.a(), downPayment, admin.participantId(), "CAPITAL_PAYMENT", 5_000_000, 5_000_000, 0, java.sql.Date.valueOf("2025-02-02"), "ACTIVE");
        Reply activeOptions = httpGet(admin, api(b.a()) + "/debts?state=ACTIVE&page=0&size=100");
        Reply paidOptions = httpGet(admin, api(b.a()) + "/debts?state=PAID&page=0&size=100");
        assertThat(activeOptions.status()).isEqualTo(200);
        assertThat(paidOptions.status()).isEqualTo(200);
        assertThat(activeOptions.body().get("content").findValuesAsText("name")).contains("Hipoteca", "Adecuaciones");
        assertThat(paidOptions.body().get("content").findValuesAsText("name")).contains("Cuota inicial histórica");
        assertThat(httpPost(admin, assets(b.a()) + "/" + asset + "/debt-links", "{\"debtId\":" + mortgage + ",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);
        assertThat(httpPost(admin, assets(b.a()) + "/" + asset + "/debt-links", "{\"debtId\":" + renovationLoan + ",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);
        assertThat(httpPost(admin, assets(b.a()) + "/" + asset + "/debt-links", "{\"debtId\":" + downPayment + ",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);

        JsonNode financing = httpGet(admin, assets(b.a()) + "/" + asset + "/financing").body();
        assertThat(financing.get("debts")).hasSize(3);
        assertThat(num(financing.get("summary").get("capitalFinanced"))).isEqualByComparingTo("175000000");
        assertThat(num(financing.get("summary").get("capitalAmortized"))).isEqualByComparingTo("5370000");
        assertThat(num(financing.get("summary").get("interestPaid"))).isEqualByComparingTo("1330000");
        assertThat(num(financing.get("summary").get("capitalPending"))).isEqualByComparingTo("169630000");
        assertThat(financing.get("debts").findValuesAsText("state")).contains("ACTIVE", "PAID");
        JsonNode assetAfterLinks = assetView(admin, b.a(), asset);
        assertThat(num(assetAfterLinks.get("equity"))).isEqualByComparingTo("130370000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ?", Long.class, b.a())).isEqualTo(0L);
    }

    @Test
    void fullFlowWithATotalDisposal() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        Reply created = newAsset(admin, a, "Casa " + System.nanoTime(), "REAL_ESTATE", "FAMILY", ",\"ownershipEffectiveFrom\":\"2026-01-01\",\"declaredAcquisitionCost\":90000000,\"acquisitionDate\":\"2025-12-01\"");
        assertThat(created.status()).isEqualTo(201);
        JsonNode v = created.body().get("asset");
        long asset = v.get("id").asLong();
        assertThat(created.body().get("replayed").asBoolean()).isFalse();
        assertThat(v.get("recognition").asText()).isEqualTo("NOT_RECOGNIZED");                       // no declared valuation yet: excluded, never zero
        assertThat(v.get("commercialValue").isNull()).isTrue();
        assertThat(v.get("attributableValue").isNull()).isTrue();
        assertThat(num(v.get("ownershipPercent"))).isEqualByComparingTo("100");
        assertThat(num(v.get("acquisitionCost").get("amount"))).isEqualByComparingTo("90000000");
        assertThat(v.get("acquisitionCost").get("basis").asText()).isEqualTo("DECLARED");
        assertThat(rows("asset_ownership_versions", a)).isEqualTo(1);

        long valuation = valuationOk(admin, a, asset, "2026-03-01", "200000000");
        JsonNode afterValuation = assetView(admin, a, asset);
        assertThat(afterValuation.get("recognition").asText()).isEqualTo("RECOGNIZED");
        assertThat(num(afterValuation.get("commercialValue").get("amount"))).isEqualByComparingTo("200000000");
        assertThat(afterValuation.get("commercialValue").get("basis").asText()).isEqualTo("DECLARED");
        assertThat(afterValuation.get("commercialValue").get("valuationId").asLong()).isEqualTo(valuation);
        assertThat(afterValuation.get("commercialValue").get("stale").asBoolean()).isFalse();
        assertThat(num(afterValuation.get("attributableValue"))).isEqualByComparingTo("200000000");

        // informative debt link: equity = value - debt, nothing is added or subtracted anywhere else
        long debt = debt(a, admin.participantId(), "MANUAL", null, "Hipoteca", 150_000_000, "ACTIVE");
        Reply link = httpPost(admin, assets(a) + "/" + asset + "/debt-links", "{\"debtId\":" + debt + ",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(link.status()).isEqualTo(201);
        JsonNode linked = assetView(admin, a, asset);
        assertThat(num(linked.get("linkedDebt").get("remainingAmount"))).isEqualByComparingTo("150000000");
        assertThat(num(linked.get("equity"))).isEqualByComparingTo("50000000");
        long otherAsset = asset(admin, a, "Otro", "FAMILY", null);
        Reply twice = httpPost(admin, assets(a) + "/" + otherAsset + "/debt-links", "{\"debtId\":" + debt + ",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(twice.status()).isEqualTo(422);
        assertThat(twice.code()).isEqualTo("ASSET_DEBT_ALLOCATION_EXCEEDS_100");

        // capitalization: the improvement is information, NEVER value
        long expense = exp(b, 12_000_000, "2026-12-10");
        long cap = capitalizeOk(admin, a, asset, "IMPROVEMENT", expense, "12000000");
        long maintenanceExpense = exp(b, 500_000, "2026-12-11");
        capitalizeOk(admin, a, asset, "MAINTENANCE", maintenanceExpense, "500000");
        JsonNode capitalized = assetView(admin, a, asset);
        assertThat(num(capitalized.get("commercialValue").get("amount"))).isEqualByComparingTo("200000000");
        assertThat(num(capitalized.get("attributableValue"))).isEqualByComparingTo("200000000");
        assertThat(num(capitalized.get("capitalizedImprovements"))).isEqualByComparingTo("12000000");
        assertThat(num(capitalized.get("improvementsSinceValuation"))).isEqualByComparingTo("12000000");
        assertThat(num(capitalized.get("investmentNotYetValued"))).isEqualByComparingTo("12000000");
        assertThat(num(capitalized.get("costBasis"))).isEqualByComparingTo("102000000");              // 90M declared + 12M, maintenance excluded
        assertThat(codes(capitalized.get("warnings"))).contains("INVESTMENT_NOT_YET_VALUED");

        // total sale: proceeds = referenced income; carrying value frozen from the valuation; recovery vs gain
        long income = inc(b, 230_000_000, "2026-12-18");
        Reply sale = dispose(admin, a, asset, "2026-12-19", "100", "[" + income(income, "230000000") + "]");
        assertThat(sale.status()).as(sale.body().toString()).isEqualTo(201);
        JsonNode d = sale.body().get("disposal");
        assertThat(num(d.get("carryingValue"))).isEqualByComparingTo("200000000");
        assertThat(num(d.get("proceedsAmount"))).isEqualByComparingTo("230000000");
        assertThat(num(d.get("recoveryOfValue"))).isEqualByComparingTo("200000000");
        assertThat(num(d.get("gainLoss"))).isEqualByComparingTo("30000000");
        assertThat(d.get("valuationId").asLong()).isEqualTo(valuation);
        JsonNode sold = sale.body().get("asset");
        assertThat(sold.get("state").asText()).isEqualTo("DISPOSED");
        assertThat(sold.get("recognition").asText()).isEqualTo("DISPOSED");
        assertThat(num(sold.get("ownershipPercent"))).isEqualByComparingTo("0");
        assertThat(num(sold.get("attributableValue"))).isEqualByComparingTo("0");                       // a real event, not an invented zero
        assertThat(codes(sold.get("warnings"))).contains("DISPOSED_ASSET_WITH_ACTIVE_DEBT");
        assertThat(rows("asset_disposal_incomes", a)).isEqualTo(1);
        assertThat(dispose(admin, a, asset, "2026-12-20", "10", "[" + income(inc(b, 1000, "2026-12-19"), "1000") + "]").code()).isEqualTo("ASSET_NOT_ACTIVE");

        // cancelling frees the incomes and removes the DISPOSAL ownership version
        long disposalId = d.get("id").asLong();
        Reply cancelled = cancelAt(admin, a, asset, "disposals", disposalId, "error de captura");
        assertThat(cancelled.status()).as(cancelled.body().toString()).isEqualTo(200);
        assertThat(cancelled.body().get("disposal").get("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.body().get("asset").get("state").asText()).isEqualTo("ACTIVE");
        assertThat(num(cancelled.body().get("asset").get("ownershipPercent"))).isEqualByComparingTo("100");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM asset_ownership_versions WHERE asset_id = ? AND status = 'ACTIVE'", Long.class, asset)).isEqualTo(1L);
        assertThat(cancelAt(admin, a, asset, "disposals", disposalId, "otra vez").body().get("replayed").asBoolean()).isTrue();
        assertThat(disposeOk(admin, a, asset, "2026-12-19", "50", "[" + income(income, "230000000") + "]")).isGreaterThan(disposalId);   // the income is free again

        // the improvement cannot be cancelled while a disposal dated after it is active? (cap dated 2026-12-10 <= disposal 2026-12-19)
        Reply blocked = cancelAt(admin, a, asset, "capitalizations", cap, "x");
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(blocked.code()).isEqualTo("ASSET_HAS_ACTIVE_DISPOSAL");
        long earlierExpense = exp(b, 1_000_000, "2026-12-01");
        Reply replacement = httpPost(admin, assets(a) + "/" + asset + "/capitalizations/" + cap + "/replace", "{\"treatment\":\"IMPROVEMENT\",\"expenseId\":" + earlierExpense
                + ",\"amount\":1000000,\"reason\":\"fecha anterior\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(replacement.status()).as(replacement.body().toString()).isEqualTo(409);
        assertThat(replacement.code()).isEqualTo("ASSET_HAS_ACTIVE_DISPOSAL");
    }

    @Test
    void allocatesOneDebtAcrossTwoAssetsAndKeepsTheSinglePaymentHistory() throws Exception {
        Base b = base();
        Actor admin = b.fx().admin();
        long car = asset(admin, b.a(), "Carro don Victor", "FAMILY", null);
        long house = asset(admin, b.a(), "Casa 82", "FAMILY", null);
        valuationOk(admin, b.a(), car, "2026-01-01", "30000000");
        valuationOk(admin, b.a(), house, "2026-01-01", "20000000");
        long debt = debt(b.a(), admin.participantId(), "MANUAL", null, "Préstamo don Víctor", 50_000_000, "ACTIVE");
        jdbc.update("UPDATE debts SET remaining_amount = ? WHERE account_id = ? AND id = ?", 50_000_000, b.a(), debt);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',?,'UNKNOWN','NONE','ACTIVE')", b.a(), debt, 50_000_000);
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, payment_date, status) VALUES (?,?,?,?,?,?,?,?,?)",
                b.a(), debt, admin.participantId(), "INSTALLMENT", 1_000_000, 600_000, 400_000, java.sql.Date.valueOf("2026-02-02"), "ACTIVE");

        Reply carLink = httpPost(admin, assets(b.a()) + "/" + car + "/debt-links", "{\"debtId\":" + debt + ",\"allocationPercent\":60,\"idempotencyKey\":\"" + key() + "\"}");
        Reply houseLink = httpPost(admin, assets(b.a()) + "/" + house + "/debt-links", "{\"debtId\":" + debt + ",\"allocationPercent\":40,\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(carLink.status()).isEqualTo(201);
        assertThat(houseLink.status()).isEqualTo(201);

        JsonNode carFinancing = httpGet(admin, assets(b.a()) + "/" + car + "/financing").body();
        JsonNode houseFinancing = httpGet(admin, assets(b.a()) + "/" + house + "/financing").body();
        assertThat(num(carFinancing.get("summary").get("capitalFinanced"))).isEqualByComparingTo("30000000");
        assertThat(num(houseFinancing.get("summary").get("capitalFinanced"))).isEqualByComparingTo("20000000");
        assertThat(num(carFinancing.get("summary").get("capitalAmortized"))).isEqualByComparingTo("360000");
        assertThat(num(houseFinancing.get("summary").get("capitalAmortized"))).isEqualByComparingTo("240000");
        assertThat(carFinancing.get("debts").get(0).get("payments")).hasSize(1);
        assertThat(houseFinancing.get("debts").get(0).get("payments")).hasSize(1);
        long carLinkId = carLink.body().get("debtLink").get("id").asLong();
        long houseLinkId = houseLink.body().get("debtLink").get("id").asLong();
        Reply replaced = httpPost(admin, assets(b.a()) + "/" + car + "/debt-links/" + carLinkId + "/replace", "{\"debtId\":" + debt + ",\"allocationPercent\":55,\"reason\":\"Ajuste carro\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(replaced.status()).isEqualTo(201);
        assertThat(httpPost(admin, assets(b.a()) + "/" + house + "/debt-links/" + houseLinkId + "/cancel", "{\"reason\":\"Financiación reasignada\"}").status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE account_id = ? AND debt_id = ?", Long.class, b.a(), debt)).isEqualTo(1L);
    }

    @Test
    void legacyLinkReplayWithDifferentAllocationIsRejected() throws Exception {
        Base b = base();
        Actor admin = b.fx().admin();
        long asset = asset(admin, b.a(), "Activo legado", "FAMILY", null);
        long debt = debt(b.a(), admin.participantId(), "MANUAL", null, "Deuda legado", 1000, "ACTIVE");
        String legacyKey = key();
        String legacyHash = com.easyfinance.funds.domain.Hashes.sha256("debtlink|" + asset + "|" + debt);
        jdbc.update("INSERT INTO asset_debt_links (account_id, asset_id, debt_id, allocation_percent, idempotency_key, request_hash, created_by) VALUES (?,?,?,?,?,?,?)",
                b.a(), asset, debt, 100, legacyKey, legacyHash, admin.userId());
        Reply changed = httpPost(admin, assets(b.a()) + "/" + asset + "/debt-links", "{\"debtId\":" + debt + ",\"allocationPercent\":60,\"idempotencyKey\":\"" + legacyKey + "\"}");
        assertThat(changed.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void partialSaleKeepsTheAssetAndCreatesAnOwnershipVersion() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Lote", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-02-01", "200000000");
        long income = inc(b, 85_000_000, "2026-12-15");
        Reply sale = dispose(admin, a, asset, "2026-12-15", "40", "[" + income(income, "85000000") + "]");
        assertThat(sale.status()).as(sale.body().toString()).isEqualTo(201);
        JsonNode d = sale.body().get("disposal");
        assertThat(num(d.get("percentBefore"))).isEqualByComparingTo("100");
        assertThat(num(d.get("carryingValue"))).isEqualByComparingTo("80000000");
        assertThat(num(d.get("recoveryOfValue"))).isEqualByComparingTo("80000000");
        assertThat(num(d.get("gainLoss"))).isEqualByComparingTo("5000000");
        JsonNode view = sale.body().get("asset");
        assertThat(view.get("state").asText()).isEqualTo("ACTIVE");                                    // DISPOSED only when the percent reaches 0
        assertThat(num(view.get("ownershipPercent"))).isEqualByComparingTo("60");
        assertThat(num(view.get("attributableValue"))).isEqualByComparingTo("120000000");
        assertThat(num(view.get("commercialValue").get("amount"))).isEqualByComparingTo("200000000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM asset_ownership_versions WHERE asset_id = ? AND origin = 'DISPOSAL' AND status = 'ACTIVE'", Long.class, asset)).isEqualTo(1L);
        // a loss: proceeds below the carrying value
        long lowIncome = inc(b, 60_000_000, "2026-12-16");
        JsonNode loss = dispose(admin, a, asset, "2026-12-16", "30", "[" + income(lowIncome, "60000000") + "]").body().get("disposal");
        assertThat(num(loss.get("percentBefore"))).isEqualByComparingTo("60");
        assertThat(num(loss.get("carryingValue"))).isEqualByComparingTo("60000000");
        assertThat(num(loss.get("gainLoss"))).isEqualByComparingTo("0");
        long smallIncome = inc(b, 10_000_000, "2026-12-17");
        JsonNode lossy = dispose(admin, a, asset, "2026-12-17", "10", "[" + income(smallIncome, "10000000") + "]").body().get("disposal");
        assertThat(num(lossy.get("carryingValue"))).isEqualByComparingTo("20000000");
        assertThat(num(lossy.get("gainLoss"))).isEqualByComparingTo("-10000000");
        assertThat(num(lossy.get("recoveryOfValue"))).isEqualByComparingTo("10000000");
        // cannot sell more than owned; the second-to-last disposal cannot be cancelled before the last one
        assertThat(dispose(admin, a, asset, "2026-12-18", "60", "[" + income(inc(b, 1000, "2026-12-18"), "1000") + "]").code()).isEqualTo("DISPOSAL_PERCENT_EXCEEDS_OWNERSHIP");
        long first = d.get("id").asLong();
        assertThat(cancelAt(admin, a, asset, "disposals", first, "orden").code()).isEqualTo("ASSET_HAS_ACTIVE_DISPOSAL");
    }

    @Test
    void valuationRules() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Carro", "FAMILY", null);                                   // ownership effective 2026-01-01
        assertThat(valuation(admin, a, asset, "2025-12-31", "1000").code()).isEqualTo("ASSET_OWNERSHIP_NOT_DEFINED");
        assertThat(valuation(admin, a, asset, "2026-12-21", "1000").code()).isEqualTo("ASSET_DATE_INVALID");               // future
        assertThat(valuation(admin, a, asset, "2026-03-01", "-1").code()).isEqualTo("ASSET_VALUATION_AMOUNT_INVALID");
        assertThat(valuation(admin, a, asset, "2026-03-01", "10.001").code()).isEqualTo("ASSET_VALUATION_AMOUNT_INVALID");
        long v1 = valuationOk(admin, a, asset, "2026-03-01", "30000000");
        Reply dup = valuation(admin, a, asset, "2026-03-01", "31000000");
        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.code()).isEqualTo("ASSET_VALUATION_DATE_DUPLICATED");
        valuationOk(admin, a, asset, "2026-09-01", "27000000");
        assertThat(num(assetView(admin, a, asset).get("commercialValue").get("amount"))).isEqualByComparingTo("27000000");   // the last one <= today
        // replace the first one on the same date: not a duplicate of itself
        Reply replaced = httpPost(admin, assets(a) + "/" + asset + "/valuations/" + v1 + "/replace", "{\"valuationDate\":\"2026-03-01\",\"amount\":31000000,\"method\":\"MARKET_REFERENCE\",\"reason\":\"ajuste\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(replaced.status()).as(replaced.body().toString()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT status FROM asset_valuations WHERE id = ?", String.class, v1)).isEqualTo("CANCELLED");
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/valuations/" + v1 + "/replace", "{\"valuationDate\":\"2026-03-01\",\"amount\":1,\"method\":\"APPRAISAL\",\"reason\":\"x\",\"idempotencyKey\":\"" + key() + "\"}").code()).isEqualTo("ASSET_RECORD_NOT_ACTIVE");
        // cancel the latest: the previous step is in force again, never an interpolation
        long latest = jdbc.queryForObject("SELECT id FROM asset_valuations WHERE asset_id = ? AND status = 'ACTIVE' AND valuation_date = '2026-09-01'", Long.class, asset);
        assertThat(cancelAt(admin, a, asset, "valuations", latest, "dato incorrecto").status()).isEqualTo(200);
        assertThat(num(assetView(admin, a, asset).get("commercialValue").get("amount"))).isEqualByComparingTo("31000000");
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/valuations/" + latest + "/cancel", "{\"reason\":\"\"}").code()).isEqualTo("ASSET_REASON_REQUIRED");
        assertThat(httpGet(admin, assets(a) + "/" + asset + "/valuations?status=CANCELLED").body().size()).isEqualTo(2);
        // stale after 12 months
        today("2027-12-20");
        JsonNode stale = assetView(admin, a, asset);
        assertThat(stale.get("commercialValue").get("stale").asBoolean()).isTrue();
        assertThat(codes(stale.get("warnings"))).contains("STALE_VALUATION");
    }

    @Test
    void ownershipVersionsAdjustmentsAndCancellation() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Finca", "FAMILY", ",\"ownershipPercent\":50");
        valuationOk(admin, a, asset, "2026-02-01", "100000000");
        assertThat(num(assetView(admin, a, asset).get("attributableValue"))).isEqualByComparingTo("50000000");
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/ownership", "{\"effectiveFrom\":\"2026-06-01\",\"percent\":101,\"idempotencyKey\":\"" + key() + "\"}").code()).isEqualTo("OWNERSHIP_PERCENT_INVALID");
        Reply adj = httpPost(admin, assets(a) + "/" + asset + "/ownership", "{\"effectiveFrom\":\"2026-06-01\",\"percent\":75,\"reason\":\"compra de parte\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(adj.status()).as(adj.body().toString()).isEqualTo(201);
        assertThat(num(adj.body().get("asset").get("attributableValue"))).isEqualByComparingTo("75000000");
        assertThat(adj.body().get("ownership").get("origin").asText()).isEqualTo("ADJUSTMENT");
        long adjId = adj.body().get("ownership").get("id").asLong();
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/ownership", "{\"effectiveFrom\":\"2026-06-01\",\"percent\":80,\"idempotencyKey\":\"" + key() + "\"}").code()).isEqualTo("ASSET_OWNERSHIP_DATE_DUPLICATED");
        // the initial version cannot go while a valuation depends on it
        long initial = jdbc.queryForObject("SELECT id FROM asset_ownership_versions WHERE asset_id = ? AND origin = 'INITIAL'", Long.class, asset);
        assertThat(cancelAt(admin, a, asset, "ownership", initial, "x").code()).isEqualTo("ASSET_OWNERSHIP_NOT_DEFINED");
        assertThat(cancelAt(admin, a, asset, "ownership", adjId, "se revierte").status()).isEqualTo(200);
        assertThat(num(assetView(admin, a, asset).get("ownershipPercent"))).isEqualByComparingTo("50");
        // versions created by a disposal are managed by the disposal
        long income = inc(b, 30_000_000, "2026-12-10");
        disposeOk(admin, a, asset, "2026-12-10", "20", "[" + income(income, "30000000") + "]");
        long dv = jdbc.queryForObject("SELECT id FROM asset_ownership_versions WHERE asset_id = ? AND origin = 'DISPOSAL' AND status = 'ACTIVE'", Long.class, asset);
        assertThat(cancelAt(admin, a, asset, "ownership", dv, "x").code()).isEqualTo("OWNERSHIP_VERSION_MANAGED_BY_DISPOSAL");
        // history behind an active disposal is frozen: no new valuation / version dated on or before it
        assertThat(valuation(admin, a, asset, "2026-12-01", "1").code()).isEqualTo("ASSET_HAS_ACTIVE_DISPOSAL");
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/ownership", "{\"effectiveFrom\":\"2026-12-05\",\"percent\":10,\"idempotencyKey\":\"" + key() + "\"}").code()).isEqualTo("ASSET_HAS_ACTIVE_DISPOSAL");
        long v = jdbc.queryForObject("SELECT id FROM asset_valuations WHERE asset_id = ?", Long.class, asset);
        assertThat(cancelAt(admin, a, asset, "valuations", v, "x").code()).isEqualTo("ASSET_HAS_ACTIVE_DISPOSAL");
    }

    @Test
    void capitalizationEligibilityAndAccumulatedAmount() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Obra", "FAMILY", null);
        long expense = exp(b, 10_000_000, "2026-12-10");
        assertThat(capitalize(admin, a, asset, "ACQUISITION", expense, "10000001").code()).isEqualTo("CAPITALIZATION_EXCEEDS_RECORD");
        capitalizeOk(admin, a, asset, "ACQUISITION", expense, "6000000");
        Reply second = capitalize(admin, a, asset, "IMPROVEMENT", expense, "4000001");
        assertThat(second.status()).isEqualTo(422);
        assertThat(second.code()).isEqualTo("CAPITALIZATION_EXPENSE_ALREADY_CLASSIFIED");
        capitalizeOk(admin, a, asset, "IMPROVEMENT", expense, "4000000");
        // ineligible expenses: cancelled, debt payment, generated from a debt payment, reconciled, unknown
        long cancelledExpense = expense(a, b.expCat(), b.pm(), admin.participantId(), 1000, "2026-12-10", "PAID", "SIMPLE", "CANCELLED");
        assertThat(capitalize(admin, a, asset, "IMPROVEMENT", cancelledExpense, "1000").code()).isEqualTo("CAPITALIZATION_EXPENSE_NOT_ELIGIBLE");
        long debt = debt(a, admin.participantId(), "MANUAL", null, "Prestamo", 1_000_000, "ACTIVE");
        long payment = debtPayment(a, debt, admin.participantId(), 100_000, "2026-12-10", "CASH_OUTFLOW");
        long generated = generatedExpense(a, b.expCat(), b.pm(), admin.participantId(), 100_000, "2026-12-10", debt, payment);
        assertThat(capitalize(admin, a, asset, "IMPROVEMENT", generated, "100000").code()).isEqualTo("CAPITALIZATION_EXPENSE_NOT_ELIGIBLE");
        long reconciled = exp(b, 100_000, "2026-12-10");
        reconcile(a, reconciled, payment, "PAYMENT_ONLY", admin.userId());
        assertThat(capitalize(admin, a, asset, "IMPROVEMENT", reconciled, "1").code()).isEqualTo("CAPITALIZATION_EXPENSE_NOT_ELIGIBLE");
        assertThat(capitalize(admin, a, asset, "IMPROVEMENT", 999_999_999L, "1").code()).isEqualTo("CAPITALIZATION_EXPENSE_NOT_ELIGIBLE");
        assertThat(capitalize(admin, a, asset, "RENOVATION", expense, "1").code()).isEqualTo("CAPITALIZATION_TREATMENT_INVALID");
        // an INSTALLMENT purchase is eligible
        long installment = expense(a, b.expCat(), b.pm(), admin.participantId(), 3_000_000, "2026-12-12", "PENDING", "INSTALLMENT", "ACTIVE");
        capitalizeOk(admin, a, asset, "ACQUISITION", installment, "3000000");
        // candidates: read-only, with what is still unclassified
        long partial = exp(b, 2_000_000, "2026-12-13");
        capitalizeOk(admin, a, asset, "IMPROVEMENT", partial, "500000");
        JsonNode page = httpGet(admin, assets(a) + "/capitalization-candidates?from=2026-12-01&to=2026-12-31").body();
        JsonNode line = null;
        for (JsonNode c : page.get("content")) {
            if (c.get("expenseId").asLong() == partial) {
                line = c;
            }
            assertThat(c.get("expenseId").asLong()).isNotIn(expense, installment);                    // fully classified: not candidates
        }
        assertThat(line).isNotNull();
        assertThat(num(line.get("unclassifiedAmount"))).isEqualByComparingTo("1500000");
        assertThat(line.get("associated").asBoolean()).isTrue();
        long before = rows("asset_capitalizations", a);
        assertThat(httpGet(admin, assets(a) + "/capitalization-candidates?minAmount=1999999").status()).isEqualTo(200);
        assertThat(rows("asset_capitalizations", a)).isEqualTo(before);
        // replace: the replaced amount is not counted twice
        long cap = jdbc.queryForObject("SELECT id FROM asset_capitalizations WHERE expense_id = ? AND status = 'ACTIVE'", Long.class, partial);
        Reply rep = httpPost(admin, assets(a) + "/" + asset + "/capitalizations/" + cap + "/replace", "{\"treatment\":\"MAINTENANCE\",\"expenseId\":" + partial + ",\"amount\":2000000,\"reason\":\"era mantenimiento\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(rep.status()).as(rep.body().toString()).isEqualTo(201);
        assertThat(num(assetView(admin, a, asset).get("capitalizedImprovements"))).isEqualByComparingTo("4000000");
    }

    @Test
    void disposalValidations() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Bodega", "FAMILY", null);
        long income = inc(b, 10_000_000, "2026-12-10");
        assertThat(dispose(admin, a, asset, "2026-12-10", "50", "[" + income(income, "10000000") + "]").code()).isEqualTo("DISPOSAL_REQUIRES_VALUATION");
        valuationOk(admin, a, asset, "2026-02-01", "20000000");
        assertThat(dispose(admin, a, asset, "2026-12-10", "50", "[]").code()).isEqualTo("DISPOSAL_PROCEEDS_NOT_FULLY_REFERENCED");
        assertThat(dispose(admin, a, asset, "2026-12-10", "50", "[" + income(999_999_999L, "10") + "]").code()).isEqualTo("DISPOSAL_PROCEEDS_NOT_FULLY_REFERENCED");
        assertThat(dispose(admin, a, asset, "2026-12-10", "50", "[" + income(income, "10000001") + "]").code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(dispose(admin, a, asset, "2026-12-10", "0", "[" + income(income, "10000000") + "]").code()).isEqualTo("OWNERSHIP_PERCENT_INVALID");
        assertThat(dispose(admin, a, asset, "2026-01-01", "50", "[" + income(income, "10000000") + "]").code()).isEqualTo("DISPOSAL_DATE_CONFLICT");
        assertThat(dispose(admin, a, asset, "2026-12-21", "50", "[" + income(income, "10000000") + "]").code()).isEqualTo("ASSET_DATE_INVALID");
        long cancelled = incomeRow(a, b.incCat(), admin.participantId(), 5000, "2026-12-10", "CANCELLED");
        assertThat(dispose(admin, a, asset, "2026-12-10", "50", "[" + income(cancelled, "5000") + "]").code()).isEqualTo("DISPOSAL_PROCEEDS_NOT_FULLY_REFERENCED");
        assertThat(rows("asset_disposals", a)).isZero();
        // one disposal over several incomes: proceeds = sum, and an income can be shared by two disposals while the cumulative amount fits
        long i2 = inc(b, 4_000_000, "2026-12-11");
        Reply two = dispose(admin, a, asset, "2026-12-12", "50", "[" + income(income, "6000000") + "," + income(i2, "4000000") + "]");
        assertThat(two.status()).as(two.body().toString()).isEqualTo(201);
        assertThat(num(two.body().get("disposal").get("proceedsAmount"))).isEqualByComparingTo("10000000");
        assertThat(two.body().get("disposal").get("incomes").size()).isEqualTo(2);
        assertThat(dispose(admin, a, asset, "2026-12-13", "10", "[" + income(income, "4000001") + "]").code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(disposeOk(admin, a, asset, "2026-12-13", "10", "[" + income(income, "4000000") + "]")).isPositive();
    }

    private static java.util.List<String> codes(JsonNode warnings) {
        java.util.List<String> out = new java.util.ArrayList<>();
        warnings.forEach(w -> out.add(w.get("code").asText()));
        return out;
    }
}
