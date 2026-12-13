package com.easyfinance.liquidity;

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

/**
 * Contract guard of EF-08: the OpenAPI generated from the running application must still contain every path, operation, schema property and required request field
 * recorded in {@code liquidity/openapi-contract.json}. Fields can be ADDED freely. Regenerate with -Def07.contract=write after a reviewed change.
 */
class LiquidityOpenApiContractIT extends LiquidityITSupport {

    private static final Path GOLDEN = Path.of("src/test/resources/liquidity/openapi-contract.json");
    private static final List<String> SCHEMAS = List.of("FinancialAccountView", "OpeningBalanceView", "LinkView", "PaymentMethodLinkView", "Warning", "UnassignedView", "BalanceView", "LedgerEntry",
            "LedgerPage", "AccountLine", "OwnerTotal", "PeriodInfo", "LiquidityView", "UnassignedMovement", "UnlinkedMethod", "IncomesWithoutDestination", "PossibleWithdrawal", "DataQualityView",
            "TransferView", "PageViewTransferView", "ReconciliationPreviewView", "ReconciliationView", "CreateFinancialAccountRequest", "UpdateFinancialAccountRequest", "OpeningBalanceRequest",
            "PaymentMethodLinkRequest", "CreateTransferRequest", "CancelRequest", "ReconciliationPreviewRequest", "CreateReconciliationRequest", "ExplainReconciliationRequest",
            "CancelReconciliationRequest", "IncomeResponseDto", "CreateIncomeRequest", "UpdateIncomeRequest");

    private JsonNode apiDocs() throws Exception {
        return JSON.readTree(MockMvcBuilders.webAppContextSetup(context).build().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
    }

    private static boolean liquidityPath(String path) {
        return !path.contains("/card-accounts/") && (path.contains("/financial-account") || path.contains("/liquidity") || path.contains("/transfers") || path.contains("/reconciliations"));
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
            if (liquidityPath(e.getKey())) {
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
            var required = node.putArray("required");
            if (schema.has("required")) {
                new TreeSet<>(list(schema.get("required").elements(), true)).forEach(required::add);
            }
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
        assertThat(actual.get("paths").size()).isGreaterThanOrEqualTo(golden.get("paths").size());
        golden.get("paths").fields().forEachRemaining(e -> e.getValue().forEach(method ->
                assertThat(list(actual.get("paths").path(e.getKey()).elements(), true)).as("operation %s %s", method.asText(), e.getKey()).contains(method.asText())));
        golden.get("schemas").fields().forEachRemaining(e -> {
            JsonNode now = actual.get("schemas").get(e.getKey());
            assertThat(now).as("schema %s", e.getKey()).isNotNull();
            assertThat(list(now.get("properties").elements(), true)).as("properties of %s", e.getKey()).containsAll(list(e.getValue().get("properties").elements(), true));
            assertThat(list(now.get("required").elements(), true)).as("required of %s", e.getKey()).containsAll(list(e.getValue().get("required").elements(), true));
        });
    }

    @Test
    void everyOperationIsDocumentedAndErrorsAreDescribed() throws Exception {
        JsonNode docs = apiDocs();
        List<String> found = new ArrayList<>();
        List<String> undocumented = new ArrayList<>();
        docs.get("paths").fields().forEachRemaining(e -> {
            if (liquidityPath(e.getKey())) {
                e.getValue().fields().forEachRemaining(op -> {
                    found.add(op.getKey().toUpperCase() + " " + e.getKey());
                    String tags = op.getValue().get("tags").toString();
                    if (!op.getValue().has("summary") || !(tags.contains("(EF-08)"))) {
                        undocumented.add(op.getKey() + " " + e.getKey());
                    }
                });
            }
        });
        assertThat(undocumented).isEmpty();
        assertThat(found).hasSize(19).contains("POST /api/v1/accounts/{accountId}/transfers", "GET /api/v1/accounts/{accountId}/liquidity", "PUT /api/v1/accounts/{accountId}/payment-methods/{paymentMethodId}/financial-account",
                "PUT /api/v1/accounts/{accountId}/financial-accounts/{id}/opening-balance", "POST /api/v1/accounts/{accountId}/financial-accounts/{financialAccountId}/reconciliations/preview",
                "GET /api/v1/accounts/{accountId}/liquidity/data-quality");
        String tags = docs.get("tags").toString();
        assertThat(tags).contains("UNASSIGNED_MOVEMENTS", "UNDATED_FINANCING_MOVEMENTS", "COVERAGE_BEFORE_OPENING", "RECONCILIATION_PREVIEW_STALE", "IDEMPOTENCY_KEY_REUSED", "TRANSFER_BEFORE_OPENING",
                "TRANSFER_SOURCE_NOT_LIQUID", "PAYMENT_METHOD_KIND_MISMATCH", "ACCOUNT_ADMIN_REQUIRED");
        var schemas = docs.get("components").get("schemas");
        assertThat(list(schemas.get("CreateTransferRequest").get("required").elements(), true)).contains("fromFinancialAccountId", "toFinancialAccountId", "amount", "transferDate", "idempotencyKey");
        assertThat(list(schemas.get("OpeningBalanceRequest").get("required").elements(), true)).contains("balanceDate", "amount", "idempotencyKey");
        assertThat(list(schemas.get("CreateReconciliationRequest").get("required").elements(), true)).contains("asOfDate", "declaredBalance", "idempotencyKey", "planHash");
        // warnings of structure (EF-09) and of data (unassigned) are separate fields
        assertThat(list(schemas.get("BalanceView").get("properties").fieldNames(), false)).contains("completeness", "structuralWarnings", "dataWarnings", "unassigned", "computedBalance");
        assertThat(list(schemas.get("LiquidityView").get("properties").fieldNames(), false)).contains("completeness", "structuralWarnings", "dataWarnings", "unassigned", "liquidTotal", "liabilityTotal", "financialNetPosition");
        assertThat(list(schemas.get("ReconciliationView").get("properties").fieldNames(), false)).contains("unassignedAmount", "differenceAfterUnassigned", "structuralWarnings", "dataWarnings", "stale");
        // additive change of an existing contract: the income destination
        assertThat(list(schemas.get("IncomeResponseDto").get("properties").fieldNames(), false)).contains("financialAccountId");
        assertThat(list(schemas.get("CreateIncomeRequest").get("properties").fieldNames(), false)).contains("financialAccountId");
        assertThat(list(schemas.get("CreateIncomeRequest").get("required").elements(), true)).doesNotContain("financialAccountId");
    }
}
