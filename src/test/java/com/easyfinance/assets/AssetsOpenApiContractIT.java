package com.easyfinance.assets;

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

/** Contract guard of EF-12 (additive): paths and schema properties recorded in {@code assets/openapi-contract.json}. Fields can be ADDED freely. Regenerate with -Def07.contract=write after a reviewed change. */
class AssetsOpenApiContractIT extends LiquidityITSupport {

    private static final Path GOLDEN = Path.of("src/test/resources/assets/openapi-contract.json");
    private static final List<String> SCHEMAS = List.of("AssetView", "AssetResult", "OwnershipResult", "ValuationResult", "DebtLinkResult", "CapitalizationResult", "DisposalResult", "OwnershipView", "ValuationView",
            "DebtLinkView", "CapitalizationView", "DisposalView", "CapitalizationCandidateView", "CommercialValue", "AcquisitionCost", "LinkedDebt", "CreateAssetRequest", "UpdateAssetRequest", "AssetStateChangeRequest",
            "AssetReasonRequest", "ValuationRequest", "OwnershipRequest", "DebtLinkRequest", "CapitalizationRequest", "DisposalRequest", "DisposalIncomeRequest", "NetWorthView", "NetWorthChangesView", "Components",
            "DebtsPrincipal", "AssetLine", "OwnerValue", "Reconciliation", "FinancialByFlows", "AssetsByValuation");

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
            if (e.getKey().contains("/assets") || e.getKey().contains("/analytics/net-worth")) {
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
    void theEndpointsAreDocumentedAndTheAdditiveFieldsOfEf09AreExposed() throws Exception {
        JsonNode docs = apiDocs();
        String base = "/api/v1/accounts/{accountId}/assets";
        for (String p : List.of("", "/{assetId}", "/capitalization-candidates", "/{assetId}/archive", "/{assetId}/reopen", "/{assetId}/valuations", "/{assetId}/valuations/{valuationId}/cancel", "/{assetId}/valuations/{valuationId}/replace",
                "/{assetId}/ownership", "/{assetId}/debt-links", "/{assetId}/capitalizations", "/{assetId}/disposals")) {
            assertThat(docs.get("paths").has(base + p)).as(p).isTrue();
        }
        assertThat(docs.get("paths").has("/api/v1/accounts/{accountId}/analytics/net-worth")).isTrue();
        assertThat(docs.get("paths").has("/api/v1/accounts/{accountId}/analytics/net-worth/changes")).isTrue();
        assertThat(docs.get("tags").toString()).contains("Assets (EF-12)").contains("Net worth (EF-12)");
        var schemas = docs.get("components").get("schemas");
        assertThat(list(schemas.get("NetWorthView").get("properties").fieldNames(), false)).contains("components", "financialNetPosition", "totalNetWorth", "netWorthExcludingLiquidity", "fundsReservedWithinLiquidity", "assets",
                "byOwner", "reconciliationToFinancialPosition", "completeness", "limitations", "structuralWarnings", "dataWarnings");
        assertThat(list(schemas.get("NetWorthChangesView").get("properties").fieldNames(), false)).contains("financialByFlows", "assetsByValuation", "totalByFlows", "bySnapshots", "difference", "explanations", "unexplained");
        assertThat(list(schemas.get("ByFlows").get("properties").fieldNames(), false)).contains("incomes", "monetaryConsumption", "withheldPrincipal", "total", "capitalizedInvestment", "assetDisposalProceeds");
        assertThat(list(schemas.get("Cash").get("properties").fieldNames(), false)).contains("assetDisposalProceeds", "netLiquidityChange");
    }
}
