package com.easyfinance.exports;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** pg_dump que falla: 500 genérico (sin filtrar la salida de la herramienta), temporal limpio y ranura liberada. */
class BackupFailureModesIT extends ExportsITSupport {

    static final Path TEMP;

    static {
        try {
            TEMP = Files.createTempDirectory("ef-backup-fail-it-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void backupProps(DynamicPropertyRegistry registry) {
        registry.add("easy-finance.backup.enabled", () -> "true");
        registry.add("easy-finance.backup.pg-dump-path", FakePgDump::fail);
        registry.add("easy-finance.backup.temp-dir", TEMP::toString);
    }

    @Test
    void failedDumpIsA500WithoutLeakingToolOutputAndLeavesNoTemporary() throws Exception {
        Actor sa = actor("safail", "SUPER_ADMIN");
        for (int i = 0; i < 2; i++) { // la segunda vez comprueba que la ranura única se liberó
            MockHttpServletResponse r = get("/api/v1/system/backup/download", sa.bearer());
            assertThat(r.getStatus()).isEqualTo(500);
            JsonNode body = new ObjectMapper().readTree(r.getContentAsString());
            assertThat(body.get("code").asText()).isEqualTo("BACKUP_FAILED");
            assertThat(r.getContentAsString()).doesNotContain("simulacro").doesNotContain(DB_PASSWORD);
            try (Stream<Path> s = Files.list(TEMP)) {
                assertThat(s.toList()).isEmpty();
            }
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE event_type = 'SYSTEM_BACKUP_GENERATED' AND actor_user_id = ?", Integer.class, sa.userId())).isZero();
    }
}
