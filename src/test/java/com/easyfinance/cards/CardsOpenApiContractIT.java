package com.easyfinance.cards;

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

/** Contract guard of EF-11 (additive): paths and schema properties recorded in {@code cards/openapi-contract.json}. Regenerate with -Def07.contract=write after a reviewed change. */
class CardsOpenApiContractIT extends LiquidityITSupport {

    private static final Path GOLDEN = Path.of("src/test/resources/cards/openapi-contract.json");
    private static final List<String> SCHEMAS = List.of("TermsView", "TermsListView", "OpeningCompositionView", "StatementView", "MovementView", "MovementPage", "BillingPeriodView", "BillingPeriodsView", "CardSummaryView",
            "CardsOverviewView", "ObligationView", "ObligationsView", "StatementComparisonView", "ComponentComparison", "ReconciliationView", "CreateTermsRequest", "SetOpeningCompositionRequest",
            "DeclareStatementRequest", "CreateMovementRequest", "RegisterReconciliationRequest", "CancelRequest");

    private JsonNode apiDocs() throws Exception {
        return JSON.readTree(MockMvcBuilders.webAppContextSetup(context).build().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
    }

    private static List<String> list(java.util.Iterator<?> it, boolean text) {
        List<String> out = new ArrayList<>();
        it.forEachRemaining(x -> out.add(text ? ((JsonNode) x).asText() : String.valueOf(x)));
        return out;
    }

    private static boolean cardPath(String p) {
        return p.contains("/card-accounts/") || p.endsWith("/cards/overview") || p.endsWith("/cards/obligations");
    }

    private ObjectNode extract(JsonNode docs) {
        ObjectNode out = JSON.createObjectNode();
        TreeMap<String, List<String>> paths = new TreeMap<>();
        docs.get("paths").fields().forEachRemaining(e -> {
            if (cardPath(e.getKey())) {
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
            var props = schemas.putObject(name).putArray("properties");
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
    void everyCardOperationIsDocumented() throws Exception {
        JsonNode docs = apiDocs();
        List<String> undocumented = new ArrayList<>();
        int[] count = {0};
        docs.get("paths").fields().forEachRemaining(e -> {
            if (cardPath(e.getKey())) {
                e.getValue().fields().forEachRemaining(op -> {
                    count[0]++;
                    if (!op.getValue().has("summary") || !op.getValue().get("tags").toString().contains("(EF-11)")) {
                        undocumented.add(op.getKey() + " " + e.getKey());
                    }
                });
            }
        });
        assertThat(undocumented).isEmpty();
        assertThat(count[0]).isEqualTo(21);
    }
}
