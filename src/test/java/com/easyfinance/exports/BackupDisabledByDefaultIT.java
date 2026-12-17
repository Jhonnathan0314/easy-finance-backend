package com.easyfinance.exports;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** Con la configuración por defecto (sin EASYFINANCE_BACKUP_ENABLED) el respaldo está deshabilitado para todos, incluido el SUPER_ADMIN. */
class BackupDisabledByDefaultIT extends ExportsITSupport {

    static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void featureIsOffUntilConfigured() throws Exception {
        Actor sa = actor("sadis", "SUPER_ADMIN");
        JsonNode status = JSON.readTree(get("/api/v1/system/backup/status", sa.bearer()).getContentAsString());
        assertThat(status.get("enabled").asBoolean()).isFalse();
        assertThat(status.get("authorized").asBoolean()).isFalse();
        assertThat(status.get("reason").asText()).contains("deshabilitado");

        MockHttpServletResponse r = get("/api/v1/system/backup/download", sa.bearer());
        assertThat(r.getStatus()).isEqualTo(409);
        assertThat(JSON.readTree(r.getContentAsString()).get("code").asText()).isEqualTo("BACKUP_DISABLED");

        Actor plain = actor("plaindis");
        assertThat(get("/api/v1/system/backup/download", plain.bearer()).getStatus()).isEqualTo(403);
        JsonNode plainStatus = JSON.readTree(get("/api/v1/system/backup/status", plain.bearer()).getContentAsString());
        assertThat(plainStatus.get("authorized").asBoolean()).isFalse();
    }
}
