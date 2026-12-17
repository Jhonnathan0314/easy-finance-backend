package com.easyfinance.exports;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Respaldo habilitado con un pg_dump falso: autorización por rol global, contenido del ZIP, checksums, manifiesto, auditoría y limpieza del temporal. */
class BackupEnabledIT extends ExportsITSupport {

    static final ObjectMapper JSON = new ObjectMapper();
    static final Path TEMP;

    static {
        try {
            TEMP = Files.createTempDirectory("ef-backup-it-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void backupProps(DynamicPropertyRegistry registry) {
        registry.add("easy-finance.backup.enabled", () -> "true");
        registry.add("easy-finance.backup.pg-dump-path", FakePgDump::ok);
        registry.add("easy-finance.backup.timeout", () -> "PT30S");
        registry.add("easy-finance.backup.temp-dir", TEMP::toString);
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                out.put(e.getName(), in.readAllBytes());
            }
        }
        return out;
    }

    private static String sha(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    @Test
    void statusReflectsRoleAndConfiguration() throws Exception {
        Actor superAdmin = actor("sa", "SUPER_ADMIN");
        Actor accountAdmin = actor("adm");
        long acc = account("Cuenta respaldo");
        join(acc, accountAdmin, "ACCOUNT_ADMIN");

        JsonNode sa = JSON.readTree(get("/api/v1/system/backup/status", superAdmin.bearer()).getContentAsString());
        assertThat(sa.get("enabled").asBoolean()).isTrue();
        assertThat(sa.get("authorized").asBoolean()).isTrue();
        assertThat(sa.has("reason")).isTrue();
        assertThat(sa.get("reason").isNull()).isTrue();

        MockHttpServletResponse adminResponse = get("/api/v1/system/backup/status", accountAdmin.bearer());
        JsonNode adm = JSON.readTree(adminResponse.getContentAsString());
        assertThat(adm.get("authorized").asBoolean()).isFalse();
        assertThat(adm.get("reason").asText()).contains("superadministrador");
        assertThat(adminResponse.getContentAsString()).doesNotContain("pg_dump").doesNotContain(FakePgDump.ok()).doesNotContain(DB_PASSWORD);
        assertThat(get("/api/v1/system/backup/status", null).getStatus()).isEqualTo(401);
    }

    @Test
    void onlyTheGlobalSuperAdminCanDownload() throws Exception {
        Actor accountAdmin = actor("adm2");
        Actor plain = actor("plain");
        long acc = account("Cuenta respaldo 2");
        join(acc, accountAdmin, "ACCOUNT_ADMIN");
        assertThat(get("/api/v1/system/backup/download", null).getStatus()).isEqualTo(401);
        for (Actor a : List.of(accountAdmin, plain)) {
            MockHttpServletResponse r = get("/api/v1/system/backup/download", a.bearer());
            assertThat(r.getStatus()).isEqualTo(403);
            assertThat(JSON.readTree(r.getContentAsString()).get("code").asText()).isEqualTo("BACKUP_FORBIDDEN");
            assertThat(r.getContentAsString()).doesNotContain("pg_dump").doesNotContain("easyfinance.dump");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE event_type = 'SYSTEM_BACKUP_DENIED' AND actor_user_id = ?", Integer.class, plain.userId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE event_type IN ('SYSTEM_BACKUP_GENERATED','SYSTEM_BACKUP_DOWNLOADED') AND actor_user_id IN (?, ?)", Integer.class,
                plain.userId(), accountAdmin.userId())).isZero();
    }

    @Test
    void downloadProducesAVerifiableZipAndCleansTheTemporary() throws Exception {
        Actor superAdmin = actor("sa2", "SUPER_ADMIN");
        MockHttpServletResponse r = get("/api/v1/system/backup/download", superAdmin.bearer());
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getContentType()).isEqualTo("application/zip");
        assertThat(r.getHeader("Content-Disposition")).matches(".*easy-finance-respaldo-\\d{4}-\\d{2}-\\d{2}-\\d{6}\\.zip.*");
        Map<String, byte[]> files = unzip(r.getContentAsByteArray());
        assertThat(files.keySet()).containsExactlyInAnyOrder("postgres/easyfinance.dump", "MANIFEST.json", "SHA256SUMS.txt", "RESTAURACION.md");

        byte[] dump = files.get("postgres/easyfinance.dump");
        String dumpText = new String(dump, 0, 400, StandardCharsets.UTF_8);
        assertThat(dumpText).startsWith("PGDMP-FAKE");
        // la línea de comandos usa -Fc --no-owner --no-privileges y NUNCA la contraseña (el doble ya falla con código 4 si aparece)
        assertThat(dumpText).contains("args: -Fc --no-owner --no-privileges --no-password --host=").contains("--dbname=");
        assertThat(dumpText).doesNotContain(DB_PASSWORD);

        JsonNode manifest = JSON.readTree(files.get("MANIFEST.json"));
        assertThat(manifest.get("generatedAtUtc").asText()).endsWith("Z");
        assertThat(manifest.get("postgres").get("serverVersion").asText()).startsWith("17");
        assertThat(manifest.get("postgres").get("pgDumpVersion").asText()).contains("pg_dump");
        assertThat(manifest.get("flyway").get("lastMigration").get("version").asText()).isEqualTo(
                jdbc.queryForObject("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1", String.class));
        assertThat(manifest.get("application").get("version").asText()).isNotBlank();
        assertThat(manifest.get("warning").asText()).contains("hashes de contraseñas");
        Map<String, JsonNode> listed = new LinkedHashMap<>();
        manifest.get("files").forEach(f -> listed.put(f.get("path").asText(), f));
        assertThat(listed.get("postgres/easyfinance.dump").get("sizeBytes").asLong()).isEqualTo(dump.length);
        assertThat(listed.get("postgres/easyfinance.dump").get("sha256").asText()).isEqualTo(sha(dump));
        assertThat(listed.get("RESTAURACION.md").get("sha256").asText()).isEqualTo(sha(files.get("RESTAURACION.md")));

        String sums = new String(files.get("SHA256SUMS.txt"), StandardCharsets.UTF_8);
        for (String name : List.of("postgres/easyfinance.dump", "MANIFEST.json", "RESTAURACION.md")) {
            assertThat(sums).contains(sha(files.get(name)) + "  " + name);
        }

        String guide = new String(files.get("RESTAURACION.md"), StandardCharsets.UTF_8);
        assertThat(guide).contains("pg_restore --no-owner --no-privileges").contains("createdb").contains("flyway_schema_history").contains("JWT_SECRET").contains("JWT_ISSUER")
                .contains("CORS_ALLOWED_ORIGINS").contains("DB_PASSWORD").contains("PostgreSQL **17 o superior**").contains("hashes de contraseñas");
        assertThat(guide).doesNotContain(DB_PASSWORD).doesNotContain("local-development-jwt-secret");

        // temporal eliminado
        try (Stream<Path> s = Files.list(TEMP)) {
            assertThat(s.toList()).isEmpty();
        }
        // auditoría: generado + descargado, con usuario, tamaño y sha256 (sin secretos)
        List<Map<String, Object>> events = jdbc.queryForList("SELECT event_type, metadata_json::text AS m, actor_user_id FROM audit_events WHERE event_type LIKE 'SYSTEM_BACKUP_%' AND actor_user_id = ? ORDER BY id",
                superAdmin.userId());
        assertThat(events).extracting(e -> e.get("event_type")).containsExactly("SYSTEM_BACKUP_GENERATED", "SYSTEM_BACKUP_DOWNLOADED");
        for (Map<String, Object> e : events) {
            assertThat(e.get("m").toString()).contains(sha(dump)).contains("\"sizeBytes\": " + dump.length).doesNotContain(DB_PASSWORD);
        }
    }

    @Test
    void anotherRequestWorksAfterTheFirstOneReleasedTheSingleSlot() throws Exception {
        Actor superAdmin = actor("sa3", "SUPER_ADMIN");
        assertThat(get("/api/v1/system/backup/download", superAdmin.bearer()).getStatus()).isEqualTo(200);
        assertThat(get("/api/v1/system/backup/download", superAdmin.bearer()).getStatus()).isEqualTo(200);
    }
}
