package com.easyfinance.receivables;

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
 * required request field recorded in {@code receivables/openapi-contract.json}. Fields can be ADDED freely; removing or renaming one fails
 * the build (the EF-05 regression where fields vanished from a response). Regenerate with -Def06.contract=write after a reviewed change.
 */
class ReceivablesOpenApiContractIT extends ReceivablesITSupport {

    private static final Path GOLDEN = Path.of("src/test/resources/receivables/openapi-contract.json");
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
            if (e.getKey().contains("/counterparties") || e.getKey().contains("/receivables")) {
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
            if (!isReceivablesSchema(name) || !schema.has("properties")) {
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

    private static boolean isReceivablesSchema(String name) {
        return List.of("ReceivableView", "ReceivableResult", "MovementView", "MovementResult", "PreviewResult", "TermsView", "TermsResult", "AmountsView", "PartialDateView",
                "PriorRecoveryView", "CounterpartyView", "CounterpartyResult", "SummaryResponse", "CurrentBlock", "CurrentTotals", "CountsByState", "CounterpartyTotals", "PeriodBlock",
                "PeriodRow", "AmountBucket", "MovementAmounts", "CashEffectAmounts", "PageResultReceivableView", "CounterpartyRequest", "CounterpartyPatchRequest", "KeyRequest",
                "ReasonRequest", "MovementBody", "TermsBody", "CreateReceivableRequest", "UpdateReceivableRequest", "RegisterMovementRequest", "ReplaceMovementRequest",
                "PreviewRequest", "RegisterTermsRequest").contains(name);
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
        if ("write".equals(System.getProperty("ef06.contract"))) {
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
    void everyOperationIsDocumentedAndErrorsAreDescribed() throws Exception {
        JsonNode docs = apiDocs();
        List<String> undocumented = new ArrayList<>();
        docs.get("paths").fields().forEachRemaining(e -> {
            if (e.getKey().contains("/counterparties") || e.getKey().contains("/receivables")) {
                e.getValue().fields().forEachRemaining(op -> {
                    if (!op.getValue().has("summary") || !op.getValue().get("tags").toString().contains("Receivables (EF-06)")) {
                        undocumented.add(op.getKey() + " " + e.getKey());
                    }
                });
            }
        });
        assertThat(undocumented).isEmpty();
        assertThat(docs.get("tags").toString()).contains("idempotencyKey").contains("RECEIVABLE_PREVIEW_STALE").contains("ACCOUNT_NOT_FOUND");
        // the idempotency key is a required, bounded request field of every domain write
        JsonNode move = docs.get("components").get("schemas").get("RegisterMovementRequest");
        assertThat(iterable(move.get("required").elements(), true)).contains("idempotencyKey", "movement");
        assertThat(move.get("properties").get("idempotencyKey").get("minLength").asInt()).isEqualTo(8);
        assertThat(move.get("properties").get("idempotencyKey").get("maxLength").asInt()).isEqualTo(100);
    }
}
