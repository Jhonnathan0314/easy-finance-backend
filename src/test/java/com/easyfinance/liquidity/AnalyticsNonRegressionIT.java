package com.easyfinance.liquidity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EF-08 golden: the legacy analytics (cashflow, monthly-summary, ...) over the realistic fixture must answer exactly what they answered BEFORE EF-08.
 * The golden file was generated with the code of {@code main} (no EF-08 code) via -Def08.golden=write; regenerate only after a reviewed analytics change.
 */
class AnalyticsNonRegressionIT extends LiquidityITSupport {

    private static final Path GOLDEN = Path.of("src/test/resources/liquidity/analytics-golden.json");

    @Test
    void legacyAnalyticsAnswerExactlyAsBeforeEf08() throws Exception {
        Fx fx = fixture();
        seedLegacy(fx);
        JsonNode actual = analyticsSnapshot(fx.admin(), fx.accountId());
        if ("write".equals(System.getProperty("ef08.golden"))) {
            Files.createDirectories(GOLDEN.getParent());
            Files.writeString(GOLDEN, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
            return;
        }
        JsonNode golden = JSON.readTree(Files.readString(GOLDEN));
        assertThat(actual.fieldNames().hasNext()).isTrue();
        assertThat(aggregationLevels(actual)).containsOnly("LEAF");
        JsonNode legacyComparable = actual.deepCopy();
        removeAggregationLevels(legacyComparable);
        assertThat(legacyComparable).isEqualTo(golden);
        actual.fields().forEachRemaining(e -> assertThat(e.getValue().get("status").asInt()).as(e.getKey()).isEqualTo(200));
    }

    private static java.util.List<String> aggregationLevels(JsonNode node) {
        java.util.List<String> levels = new java.util.ArrayList<>();
        collectAggregationLevels(node, levels);
        return levels;
    }

    private static void collectAggregationLevels(JsonNode node, java.util.List<String> levels) {
        if (node.isObject()) {
            if (node.has("aggregationLevel")) {
                levels.add(node.get("aggregationLevel").asText());
            }
            node.elements().forEachRemaining(child -> collectAggregationLevels(child, levels));
        } else if (node.isArray()) {
            node.elements().forEachRemaining(child -> collectAggregationLevels(child, levels));
        }
    }

    private static void removeAggregationLevels(JsonNode node) {
        if (node.isObject()) {
            ((ObjectNode) node).remove("aggregationLevel");
            // CICLOS-01 F1: campos aditivos del resumen mensual; los valores heredados deben seguir idénticos
            ((ObjectNode) node).remove("incomeBasis");
            ((ObjectNode) node).remove("assignedIncome");
            ((ObjectNode) node).remove("receivedIncome");
            ((ObjectNode) node).remove("netReceivedCashflow");
            // CICLOS-01 F4: puente informativo aditivo; las cifras heredadas deben seguir idénticas
            ((ObjectNode) node).remove("incomeBridge");
            node.elements().forEachRemaining(AnalyticsNonRegressionIT::removeAggregationLevels);
        } else if (node.isArray()) {
            node.elements().forEachRemaining(AnalyticsNonRegressionIT::removeAggregationLevels);
        }
    }
}
