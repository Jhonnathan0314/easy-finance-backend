package com.easyfinance.exports.backup;

import com.easyfinance.exports.BackupProperties;
import com.easyfinance.exports.FakePgDump;
import com.easyfinance.exports.shared.BackupFailedException;
import com.easyfinance.exports.shared.ExportBusyException;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Lógica del respaldo sin base de datos real: autorización, semáforo único, limpieza de temporales, tiempo máximo y barrido de huérfanos. */
class BackupServiceTest {

    @TempDir Path temp;
    private final List<AuditEvent> audited = new ArrayList<>();
    private CurrentUser user = new CurrentUser(1L, 1L, "sa@example.com", java.util.Set.of("SUPER_ADMIN"), true);

    @BeforeEach
    void reset() {
        audited.clear();
    }

    private BackupService service(boolean enabled, String pgDump, Duration timeout) {
        BackupProperties props = new BackupProperties(enabled, pgDump, timeout, temp.toString());
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("SHOW server_version", String.class)).thenReturn("17.2");
        when(jdbc.queryForList(anyString())).thenReturn(List.of(Map.of("version", "67", "description", "asset debt link allocations")));
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        return new BackupService(props, () -> Optional.ofNullable(user), audited::add, tx, jdbc, new BackupTempFiles(props), new BusinessClock(), "jdbc:postgresql://postgres:5432/easy_finance",
                "easy_finance", "S3cr3t-Pw");
    }

    private long tempEntries() throws Exception {
        try (Stream<Path> s = Files.list(temp)) {
            return s.count();
        }
    }

    @Test
    void statusExplainsWhyNotWithoutRevealingConfiguration() {
        BackupService disabled = service(false, "pg_dump", Duration.ofMinutes(1));
        assertThat(disabled.status()).isEqualTo(new BackupService.Status(false, false, "El respaldo completo está deshabilitado en este entorno."));
        user = new CurrentUser(2L, 2L, "u@example.com", java.util.Set.of("USER"), true);
        BackupService enabled = service(true, "/ruta/secreta/pg_dump", Duration.ofMinutes(1));
        BackupService.Status s = enabled.status();
        assertThat(s.enabled()).isTrue();
        assertThat(s.authorized()).isFalse();
        assertThat(s.reason()).doesNotContain("/ruta/secreta").contains("superadministrador");
        user = new CurrentUser(1L, 1L, "sa@example.com", java.util.Set.of("SUPER_ADMIN"), true);
        assertThat(enabled.status()).isEqualTo(new BackupService.Status(true, true, null));
    }

    @Test
    void nonSuperAdminIsForbiddenAndNothingIsExecuted() throws Exception {
        user = new CurrentUser(2L, 2L, "adm@example.com", java.util.Set.of("USER"), true);
        BackupService service = service(true, FakePgDump.ok(), Duration.ofMinutes(1));
        assertThatThrownBy(service::prepare).isInstanceOf(ForbiddenOperationException.class);
        assertThat(tempEntries()).isZero();
        assertThat(audited).extracting(AuditEvent::eventType).containsExactly("SYSTEM_BACKUP_DENIED");
        BackupService off = service(false, FakePgDump.ok(), Duration.ofMinutes(1));
        assertThatThrownBy(off::prepare).isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void disabledByDefaultIsAConflictEvenForTheSuperAdmin() {
        assertThatThrownBy(() -> service(false, FakePgDump.ok(), Duration.ofMinutes(1)).prepare()).isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BACKUP_DISABLED");
        assertThat(new BackupProperties(false, null, null, null).enabled()).isFalse();
        assertThat(new BackupProperties(false, null, null, null).pgDumpPath()).isEqualTo("pg_dump");
    }

    @Test
    void onlyOneBackupAtATimeAndTheSlotIsReleasedOnClose() throws Exception {
        BackupService service = service(true, FakePgDump.ok(), Duration.ofMinutes(1));
        BackupService.BackupJob first = service.prepare();
        assertThat(tempEntries()).isEqualTo(1);
        assertThatThrownBy(service::prepare).isInstanceOf(ExportBusyException.class).extracting("code").isEqualTo("BACKUP_BUSY");
        first.close();
        first.close(); // idempotente
        assertThat(tempEntries()).isZero();
        try (BackupService.BackupJob second = service.prepare()) {
            assertThat(second.filename()).matches("easy-finance-respaldo-\\d{4}-\\d{2}-\\d{2}-\\d{6}\\.zip");
        }
        assertThat(tempEntries()).isZero();
    }

    @Test
    void failuresAndTimeoutsCleanTheTemporaryAndReleaseTheSlot() throws Exception {
        BackupService failing = service(true, FakePgDump.fail(), Duration.ofMinutes(1));
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(failing::prepare).isInstanceOf(BackupFailedException.class).hasMessageNotContaining("simulacro");
            assertThat(tempEntries()).isZero();
        }
        BackupService slow = service(true, FakePgDump.slow(), Duration.ofSeconds(2));
        assertThatThrownBy(slow::prepare).isInstanceOf(BackupFailedException.class).extracting("code").isEqualTo("BACKUP_TIMEOUT");
        assertThat(tempEntries()).isZero();
        BackupService missingTool = service(true, temp.resolve("no-existe").toString(), Duration.ofSeconds(2));
        assertThatThrownBy(missingTool::prepare).isInstanceOf(BackupFailedException.class).extracting("code").isEqualTo("BACKUP_TOOL_UNAVAILABLE");
        assertThat(tempEntries()).isZero();
        // tras todos los fallos la ranura está libre
        try (BackupService.BackupJob job = service(true, FakePgDump.ok(), Duration.ofMinutes(1)).prepare()) {
            assertThat(job.dumpPath()).exists();
        }
        // solo el respaldo exitoso final se audita como generado; los fallidos no
        assertThat(audited).extracting(AuditEvent::eventType).containsExactly("SYSTEM_BACKUP_GENERATED");
    }

    @Test
    void generationIsAuditedWithoutSecretsAndTheZipIsWrittenFromTheTemporaryFile() throws Exception {
        BackupService service = service(true, FakePgDump.ok(), Duration.ofMinutes(1));
        try (BackupService.BackupJob job = service.prepare()) {
            assertThat(audited).hasSize(1);
            AuditEvent generated = audited.get(0);
            assertThat(generated.eventType()).isEqualTo("SYSTEM_BACKUP_GENERATED");
            assertThat(generated.actorUserId()).isEqualTo(1L);
            assertThat(generated.metadata()).containsKeys("sizeBytes", "sha256");
            assertThat(generated.metadata().toString()).doesNotContain("S3cr3t-Pw");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            job.writeTo(out);
            assertThat(out.size()).isGreaterThan(300_000);
            assertThat(audited).extracting(AuditEvent::eventType).containsExactly("SYSTEM_BACKUP_GENERATED", "SYSTEM_BACKUP_DOWNLOADED");
        }
    }

    @Test
    void orphanTemporariesAreSweptButUnrelatedFilesAreKept() throws Exception {
        Files.createDirectories(temp.resolve("ef-backup-abc123"));
        Files.writeString(temp.resolve("ef-backup-abc123").resolve("easyfinance.dump"), "huérfano");
        Files.createDirectories(temp.resolve("ef-backup-def456"));
        Files.createDirectories(temp.resolve("otra-cosa"));
        Files.writeString(temp.resolve("ef-backup-no-es-dir.txt"), "x");
        BackupTempFiles files = new BackupTempFiles(new BackupProperties(true, null, null, temp.toString()));
        assertThat(files.sweep()).isEqualTo(2);
        assertThat(temp.resolve("ef-backup-abc123")).doesNotExist();
        assertThat(temp.resolve("otra-cosa")).exists();
        assertThat(temp.resolve("ef-backup-no-es-dir.txt")).exists();
    }
}
