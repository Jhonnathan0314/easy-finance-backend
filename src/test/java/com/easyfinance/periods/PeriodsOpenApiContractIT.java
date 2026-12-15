package com.easyfinance.periods;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract guard: the OpenAPI generated from the running application must still contain every path, operation, schema property and
 * required request field recorded in {@code periods/openapi-contract.json}. Fields can be ADDED freely; removing or renaming one fails
 * the build (the EF-05 regression where fields vanished from a response). Regenerate with -Def07.contract=write after a reviewed change.
 */
class PeriodsOpenApiContractIT extends PeriodsITSupport {

    private static final Path GOLDEN = Path.of("src/test/resources/periods/openapi-contract.json");
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired WebApplicationContext context;

    private JsonNode apiDocs() throws Exception {
        return JSON.readTree(MockMvcBuilders.webAppContextSetup(context).build().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
    }

    /** schemaName -> properties, and the required properties; only receivables schemas and paths. */
    private ObjectNode extract(JsonNode docs) {
        ObjectNode out = JSON.createObjectNode();
        TreeMap<String, List<String>> paths = new TreeMap<>();
        docs.get("paths").fields().forEachRemaining(e -> {
            if (isPeriodsPath(e.getKey())) {
                List<String> methods = new ArrayList<>();
                e.getValue().fieldNames().forEachRemaining(methods::add);
                methods.sort(String::compareTo);
                paths.put(e.getKey(), methods);
            }
        });
        ObjectNode pathNode = out.putObject("paths");
        paths.forEach((k, v) -> { var arr = pathNode.putArray(k); v.forEach(arr::add); });
        ObjectNode schemas = out.putObject("schemas");
        TreeSet<String> names = new TreeSet<>();
        docs.get("components").get("schemas").fieldNames().forEachRemaining(names::add);
        for (String name : names) {
            JsonNode schema = docs.get("components").get("schemas").get(name);
            if (!isPeriodsSchema(name) || !schema.has("properties")) {
                continue;
            }
            ObjectNode node = schemas.putObject(name);
            var props = node.putArray("properties");
            new TreeSet<String>(iterable(schema.get("properties").fieldNames())).forEach(props::add);
            var required = node.putArray("required");
            if (schema.has("required")) {
                new TreeSet<String>(iterable(schema.get("required").elements(), true)).forEach(required::add);
            }
        }
        return out;
    }

    private static boolean isPathOf(String path) {
        return path.contains("/period-config") || path.contains("/periods") || path.contains("/cycle-adaptation-proposal") || path.contains("/period-adaptation");
    }

    private static boolean isPeriodsPath(String path) {
        return isPathOf(path);
    }

    private static boolean isPeriodsSchema(String name) {
        return List.of("PeriodConfigView", "ConfigItem", "PeriodView", "SetPeriodConfigRequest", "CycleAdaptationProposalResponse", "Item", "Conflict", "BudgetResponseDto",
                "MonthlySummaryResponseDto", "BudgetSummaryResponseDto", "BudgetVsExpensesByCategoryResponseDto", "CashflowResponseDto", "CashflowItemDto",
                "ApplyPeriodAdaptationRequest", "AdaptationPlanView", "AdaptationItemView", "AdaptationConfigView", "AdaptationBlockerView", "AdaptationCountSum", "AdaptationSummaryView",
                "AdaptationApplyView", "AdaptedItemView", "AdaptationRangeView").contains(name);
    }

    private static List<String> iterable(java.util.Iterator<?> it) {
        return iterable(it, false);
    }

    private static List<String> iterable(java.util.Iterator<?> it, boolean text) {
        List<String> list = new ArrayList<>();
        it.forEachRemaining(x -> list.add(text ? ((JsonNode) x).asText() : String.valueOf(x)));
        return list;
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
        assertThat(actual.get("paths").size()).as("documented receivables paths").isGreaterThanOrEqualTo(golden.get("paths").size());
        golden.get("paths").fields().forEachRemaining(e -> e.getValue().forEach(method ->
                assertThat(iterable(actual.get("paths").path(e.getKey()).elements(), true)).as("operation %s %s", method.asText(), e.getKey()).contains(method.asText())));
        golden.get("schemas").fields().forEachRemaining(e -> {
            JsonNode now = actual.get("schemas").get(e.getKey());
            assertThat(now).as("schema %s", e.getKey()).isNotNull();
            assertThat(iterable(now.get("properties").elements(), true)).as("properties of %s", e.getKey()).containsAll(iterable(e.getValue().get("properties").elements(), true));
            assertThat(iterable(now.get("required").elements(), true)).as("required of %s", e.getKey()).containsAll(iterable(e.getValue().get("required").elements(), true));
        });
    }

    @Test
    void everyPeriodOperationIsDocumentedAndErrorsAreDescribed() throws Exception {
        JsonNode docs = apiDocs();
        List<String> undocumented = new ArrayList<>();
        List<String> found = new ArrayList<>();
        docs.get("paths").fields().forEachRemaining(e -> {
            if (e.getKey().contains("/period-config") || e.getKey().contains("/periods")) {
                e.getValue().fields().forEachRemaining(op -> {
                    found.add(op.getKey() + " " + e.getKey());
                    if (!op.getValue().has("summary") || !op.getValue().get("tags").toString().contains("Financial periods (EF-07)")) {
                        undocumented.add(op.getKey() + " " + e.getKey());
                    }
                });
            }
        });
        assertThat(undocumented).isEmpty();
        assertThat(found).hasSize(5); // + GET /period-config/preview (CICLOS-01 F2)
        assertThat(docs.get("tags").toString()).contains("PERIOD_CONFIG_EFFECTIVE_IN_PAST").contains("PERIOD_CONFIG_INVALID_DAY").contains("PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS");
        JsonNode request = docs.get("components").get("schemas").get("SetPeriodConfigRequest");
        // CICLOS-01 F2: the body is {cycleStartDay, previewHash}; effectiveYear/effectiveMonth stay as optional, deprecated fields of the closed forward-only model
        assertThat(iterable(request.get("required").elements(), true)).containsExactly("cycleStartDay");
        assertThat(iterable(request.get("properties").fieldNames(), false)).contains("previewHash", "effectiveYear", "effectiveMonth");
    }

    @Test
    void periodAdaptationOperationsAreDocumented() throws Exception {
        JsonNode docs = apiDocs();
        String preview = "/api/v1/accounts/{accountId}/budgets/period-adaptation/preview";
        String apply = "/api/v1/accounts/{accountId}/budgets/period-adaptation/apply";
        assertThat(docs.get("paths").has(preview)).isTrue();
        assertThat(docs.get("paths").has(apply)).isTrue();
        assertThat(docs.get("paths").get(preview).has("get")).isTrue();
        assertThat(docs.get("paths").get(apply).has("post")).isTrue();
        for (String path : List.of(preview, apply)) {
            docs.get("paths").get(path).fields().forEachRemaining(op -> {
                assertThat(op.getValue().has("summary")).isTrue();
                assertThat(op.getValue().get("tags").toString()).contains("Budget period adaptation (COR-04B)");
            });
        }
        assertThat(docs.get("tags").toString()).contains("BUDGET_ADAPTATION_PLAN_STALE").contains("BUDGET_ADAPTATION_BLOCKED").contains("BUDGET_PERIOD_CLOSED");
        assertThat(iterable(docs.get("components").get("schemas").get("ApplyPeriodAdaptationRequest").get("required").elements(), true)).contains("planHash");
        assertThat(iterable(docs.get("components").get("schemas").get("AdaptationPlanView").get("properties").fieldNames())).contains("accountId", "businessDate", "configs", "planHash", "items", "summary");
        assertThat(iterable(docs.get("components").get("schemas").get("AdaptationItemView").get("properties").fieldNames()))
                .contains("budgetId", "year", "month", "status", "currentPeriodType", "currentStart", "currentEnd", "targetPeriodType", "targetStart", "targetEnd", "transition", "action",
                        "blockers", "activeSubBudgets", "plannedTotal", "impactsByStatus", "expensesCurrentRange", "expensesTargetRange");
        assertThat(iterable(docs.get("components").get("schemas").get("AdaptationApplyView").get("properties").fieldNames())).contains("status", "planHash", "appliedAt", "adapted");
    }
}
