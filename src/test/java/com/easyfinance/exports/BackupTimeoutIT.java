package com.easyfinance.exports;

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

/** Un pg_dump que no termina se cancela al agotarse el tiempo: 504 claro y temporal eliminado. */
class BackupTimeoutIT extends ExportsITSupport {

    static final Path TEMP;

    static {
        try {
            TEMP = Files.createTempDirectory("ef-backup-timeout-it-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void backupProps(DynamicPropertyRegistry registry) {
        registry.add("easy-finance.backup.enabled", () -> "true");
        registry.add("easy-finance.backup.pg-dump-path", FakePgDump::slow);
        registry.add("easy-finance.backup.timeout", () -> "PT2S");
        registry.add("easy-finance.backup.temp-dir", TEMP::toString);
    }

    @Test
    void timeoutCancelsTheDumpAndCleansUp() throws Exception {
        Actor sa = actor("satimeout", "SUPER_ADMIN");
        MockHttpServletResponse r = get("/api/v1/system/backup/download", sa.bearer());
        assertThat(r.getStatus()).isEqualTo(504);
        assertThat(new ObjectMapper().readTree(r.getContentAsString()).get("code").asText()).isEqualTo("BACKUP_TIMEOUT");
        try (Stream<Path> s = Files.list(TEMP)) {
            assertThat(s.toList()).isEmpty();
        }
    }
}
