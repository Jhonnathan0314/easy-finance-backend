package com.easyfinance.funds;

import com.easyfinance.liquidity.LiquidityITSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/** Contract guard of EF-10 (additive): paths and schema properties recorded in {@code funds/openapi-contract.json}. Fields can be ADDED freely. Regenerate with -Def07.contract=write after a reviewed change. */
class FundsOpenApiContractIT extends LiquidityITSupport {

    private static final Path GOLDEN = Path.of("src/test/resources/funds/openapi-contract.json");
    private static final List<String> SCHEMAS = List.of("FundView", "FundTarget", "FundSuggestedContribution", "FundHeld", "FundReconciliation", "FundMovementView", "FundMovementResult", "FundTargetHistoryView", "FundRenewalResult", "FundSummaryView",
            "FundSummaryLine", "FundAvailabilityView", "FundAccountAvailability", "FundExpenseCoverageView", "FundExpenseCoverageLine", "CreateFundRequest", "UpdateFundRequest", "FundStateChangeRequest", "RenewFundRequest",
            "RegisterFundMovementRequest", "CancelFundMovementRequest", "FundEligibleTransfersView", "FundEligibleTransfer", "CardObligationsView", "CardObligationLine", "CardPaymentReserve", "FundEligibleCardPaymentsView", "FundEligibleCardPayment");

    private JsonNode apiDocs() throws Exception {
        return JSON.readTree(MockMvcBuilders.webAppContextSetup(context).build().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
    }

    private static List<String> list(java.util.Iterator<?> it, boolean text) {
        List<String> out = new ArrayList<>();
        it.forEachRemaining(x -> out.add(text ? ((JsonNode) x).asText() : String.valueOf(x)));
        return out;
    }

    private ObjectNode extract(JsonNode docs) {
        ObjectNode out = JSON.createObjectNode();
        TreeMap<String, List<String>> paths = new TreeMap<>();
        docs.get("paths").fields().forEachRemaining(e -> {
            if (e.getKey().contains("/funds") || e.getKey().endsWith("/fund-coverage")) {
                List<String> methods = list(e.getValue().fieldNames(), false);
                methods.sort(String::compareTo);
                paths.put(e.getKey(), methods);
            }
        });
        ObjectNode pathNode = out.putObject("paths");
        paths.forEach((k, v) -> {
            var arr = pathNode.putArray(k);
            v.forEach(arr::add);
        });
        ObjectNode schemas = out.putObject("schemas");
        for (String name : new TreeSet<>(SCHEMAS)) {
            JsonNode schema = docs.get("components").get("schemas").get(name);
            if (schema == null || !schema.has("properties")) {
                continue;
            }
            ObjectNode node = schemas.putObject(name);
            var props = node.putArray("properties");
            new TreeSet<>(list(schema.get("properties").fieldNames(), false)).forEach(props::add);
        }
        return out;
    }

    @Test
    void generatedOpenApiStillContainsTheRecordedContract() throws Exception {
        ObjectNode actual = extract(apiDocs());
        if ("write".equals(System.getProperty("ef07.contract"))) {
            Files.createDirectories(GOLDEN.getParent());
            Files.writeString(GOLDEN, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
            return;
        }
        JsonNode golden = JSON.readTree(Files.readString(GOLDEN));
        golden.get("paths").fields().forEachRemaining(e -> e.getValue().forEach(method ->
                assertThat(list(actual.get("paths").path(e.getKey()).elements(), true)).as("operation %s %s", method.asText(), e.getKey()).contains(method.asText())));
        golden.get("schemas").fields().forEachRemaining(e -> {
            JsonNode now = actual.get("schemas").get(e.getKey());
            assertThat(now).as("schema %s", e.getKey()).isNotNull();
            assertThat(list(now.get("properties").elements(), true)).as("properties of %s", e.getKey()).containsAll(list(e.getValue().get("properties").elements(), true));
        });
    }

    @Test
    void theEndpointsAreDocumentedAndTheDerivedAvailabilityFieldsAreExposed() throws Exception {
        JsonNode docs = apiDocs();
        String base = "/api/v1/accounts/{accountId}/funds";
        for (String p : List.of("", "/availability", "/summary", "/{fundId}", "/{fundId}/movements", "/{fundId}/movements/{movementId}/cancel", "/{fundId}/movements/{movementId}/replace", "/{fundId}/renew",
                "/{fundId}/close", "/{fundId}/reopen", "/{fundId}/archive", "/{fundId}/target-history", "/{fundId}/eligible-transfers")) {
            assertThat(docs.get("paths").has(base + p)).as(p).isTrue();
        }
        assertThat(docs.get("paths").has("/api/v1/accounts/{accountId}/expenses/{expenseId}/fund-coverage")).isTrue();
        assertThat(docs.get("tags").toString()).contains("Funds (EF-10)").contains("Fund movements (EF-10)");
        var schemas = docs.get("components").get("schemas");
        assertThat(list(schemas.get("FundAvailabilityView").get("properties").fieldNames(), false)).contains("total", "reserved", "free", "availableToSpend", "reservedLabel", "individualReservedAggregate", "availability",
                "completeness", "limitations", "dataWarnings", "byAccount");
        assertThat(list(schemas.get("FundView").get("properties").fieldNames(), false)).contains("balance", "target", "shortfall", "coverage", "suggestedContribution", "held", "dataWarnings", "renewalCount", "version");
    }

    @Test
    void finalAdjustmentsAreAdditive() throws Exception {
        var schemas = apiDocs().get("components").get("schemas");
        assertThat(list(schemas.get("FundSuggestedContribution").get("properties").fieldNames(), false)).contains("periodType", "currentCycleLabel", "cycleStartDay", "cycleSource", "cycleTransition");
        assertThat(list(schemas.get("FundSummaryView").get("properties").fieldNames(), false)).contains("cycleStartDay", "cycleSource", "cycleTransition");
        assertThat(list(schemas.get("FundEligibleTransfersView").get("properties").fieldNames(), false)).contains("fundId", "heldFinancialAccountId", "replacingMovementId", "transfers");
        assertThat(list(schemas.get("FundEligibleTransfer").get("properties").fieldNames(), false)).contains("transferId", "date", "amount", "referenced", "remaining", "fromFinancialAccountId", "fromFinancialAccountName");
        assertThat(list(schemas.get("FundStateChangeRequest").get("properties").fieldNames(), false)).contains("reason", "confirmReleaseBalance");
    }
}
