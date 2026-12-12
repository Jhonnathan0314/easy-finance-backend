package com.easyfinance.liquidity;

import com.fasterxml.jackson.databind.JsonNode;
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
        assertThat(actual).isEqualTo(golden);
        actual.fields().forEachRemaining(e -> assertThat(e.getValue().get("status").asInt()).as(e.getKey()).isEqualTo(200));
    }
}
