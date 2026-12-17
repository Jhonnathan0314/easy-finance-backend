package com.easyfinance.exports.backup;

import com.easyfinance.exports.BackupProperties;
import com.easyfinance.exports.shared.BackupFailedException;
import com.easyfinance.exports.shared.ExportBusyException;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Respaldo completo (solo SUPER_ADMIN). pg_dump se ejecuta con una lista fija de argumentos (sin shell), la contraseña va por PGPASSWORD del proceso hijo, el
 * volcado se escribe a un temporal en disco (nunca en memoria) calculando su SHA-256 en streaming, y el ZIP se transmite leyendo de ese archivo. Un solo
 * respaldo a la vez; el temporal se borra siempre (finally) y al arrancar se barren los huérfanos.
 */
@Service
public class BackupService {

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    static final String DUMP_ENTRY = "postgres/easyfinance.dump";
    private static final Logger log = LoggerFactory.getLogger(BackupService.class);
    private static final int BUFFER = 64 * 1024;
    static final String SENSITIVITY_WARNING = "Este respaldo contiene TODA la base de datos, incluidos hashes de contraseñas, tokens de sesión y datos financieros "
            + "personales de todas las cuentas. Trátelo como un secreto.";

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    public record Status(boolean enabled, boolean authorized, String reason) {
    }

    private final BackupProperties properties;
    private final CurrentUserProvider currentUser;
    private final AuditEventPort audit;
    private final PlatformTransactionManager txManager;
    private final JdbcTemplate jdbc;
    private final BackupTempFiles tempFiles;
    private final BusinessClock clock;
    private final String datasourceUrl;
    private final String datasourceUser;
    private final String datasourcePassword;
    private final Semaphore single = new Semaphore(1);
    private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public BackupService(BackupProperties properties, CurrentUserProvider currentUser, AuditEventPort audit, PlatformTransactionManager txManager, JdbcTemplate jdbc,
                         BackupTempFiles tempFiles, BusinessClock clock, @Value("${spring.datasource.url}") String datasourceUrl,
                         @Value("${spring.datasource.username}") String datasourceUser, @Value("${spring.datasource.password}") String datasourcePassword) {
        this.properties = properties;
        this.currentUser = currentUser;
        this.audit = audit;
        this.txManager = txManager;
        this.jdbc = jdbc;
        this.tempFiles = tempFiles;
        this.clock = clock;
        this.datasourceUrl = datasourceUrl;
        this.datasourceUser = datasourceUser;
        this.datasourcePassword = datasourcePassword;
    }

    // ------------------------------------------------------------------ estado

    public Status status() {
        CurrentUser user = currentUser.currentUser().orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        boolean enabled = properties.enabled();
        boolean superAdmin = user.hasGlobalRole(SUPER_ADMIN);
        if (!superAdmin) {
            return new Status(enabled, false, "Solo un superadministrador del sistema puede generar el respaldo completo.");
        }
        if (!enabled) {
            return new Status(false, false, "El respaldo completo está deshabilitado en este entorno.");
        }
        return new Status(true, true, null);
    }

    // ------------------------------------------------------------------ generación

    /** Autoriza, reserva el único cupo, genera el volcado y registra {@code SYSTEM_BACKUP_GENERATED}. El llamador debe cerrar el trabajo (borra el temporal). */
    public BackupJob prepare() {
        CurrentUser user = currentUser.currentUser().orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        if (!user.hasGlobalRole(SUPER_ADMIN)) {
            recordDenied(user);
            throw new ForbiddenOperationException("BACKUP_FORBIDDEN", "No tiene permiso para generar el respaldo completo.");
        }
        if (!properties.enabled()) {
            throw new ConflictException("BACKUP_DISABLED", "El respaldo completo está deshabilitado en este entorno.");
        }
        if (!single.tryAcquire()) {
            throw new ExportBusyException("BACKUP_BUSY", "Ya hay un respaldo generándose. Inténtelo de nuevo cuando termine.", false);
        }
        Path dir = null;
        try {
            DbTarget target = DbTarget.parse(datasourceUrl, datasourceUser, datasourcePassword);
            dir = tempFiles.create();
            Path dump = dir.resolve("easyfinance.dump");
            Instant now = clock.now();
            String pgDumpVersion = pgDumpVersion();
            DumpResult result = runDump(target, dump);
            BackupJob job = buildJob(user, dir, dump, result, pgDumpVersion, now);
            recordGenerated(user, job);
            return job;
        } catch (RuntimeException | IOException ex) {
            BackupTempFiles.deleteQuietly(dir);
            single.release();
            if (ex instanceof RuntimeException re) {
                throw re;
            }
            log.error("Respaldo: error de E/S ({})", ex.getClass().getSimpleName());
            throw new BackupFailedException("BACKUP_FAILED", "No se pudo generar el respaldo.");
        }
    }

    record DumpResult(long size, String sha256) {
    }

    private String pgDumpVersion() {
        try {
            Process p = new ProcessBuilder(PgDumpCommand.versionArguments(properties.pgDumpPath())).redirectErrorStream(true).start();
            String out;
            try (InputStream in = p.getInputStream()) {
                out = new String(in.readNBytes(512), StandardCharsets.UTF_8).trim();
            }
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "desconocida";
            }
            return out.isEmpty() ? "desconocida" : out.lines().findFirst().orElse("desconocida");
        } catch (IOException ex) {
            throw new BackupFailedException("BACKUP_TOOL_UNAVAILABLE", "La herramienta de respaldo (pg_dump) no está disponible en el servidor.");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BackupFailedException("BACKUP_FAILED", "No se pudo generar el respaldo.");
        }
    }

    /** Ejecuta pg_dump y escribe su salida estándar a {@code dump} calculando el SHA-256 en streaming. */
    DumpResult runDump(DbTarget target, Path dump) throws IOException {
        Path errFile = dump.resolveSibling("pg_dump.err");
        ProcessBuilder pb = new ProcessBuilder(PgDumpCommand.dumpArguments(properties.pgDumpPath(), target));
        pb.environment().putAll(PgDumpCommand.extraEnvironment(target));
        pb.redirectError(errFile.toFile());
        Process process = pb.start();
        MessageDigest digest = sha256();
        long[] size = {0};
        IOException[] copyError = {null};
        Thread copier = new Thread(() -> {
            try (InputStream in = process.getInputStream(); OutputStream out = Files.newOutputStream(dump)) {
                byte[] buf = new byte[BUFFER];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                    digest.update(buf, 0, n);
                    size[0] += n;
                }
            } catch (IOException ex) {
                copyError[0] = ex;
            }
        }, "backup-pgdump-copier");
        copier.setDaemon(true);
        copier.start();
        try {
            if (!process.waitFor(properties.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                copier.join(5000);
                throw new BackupFailedException("BACKUP_TIMEOUT", "El respaldo superó el tiempo máximo permitido y se canceló.", true);
            }
            copier.join();
        } catch (InterruptedException ex) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new BackupFailedException("BACKUP_FAILED", "No se pudo generar el respaldo.");
        }
        if (copyError[0] != null) {
            throw copyError[0];
        }
        if (process.exitValue() != 0 || size[0] == 0) {
            String err = Files.exists(errFile) ? new String(Files.readAllBytes(errFile), StandardCharsets.UTF_8) : "";
            log.error("pg_dump terminó con código {}: {}", process.exitValue(), err.length() > 500 ? err.substring(0, 500) : err);
            throw new BackupFailedException("BACKUP_FAILED", "No se pudo generar el respaldo. Revise los registros del servidor.");
        }
        Files.deleteIfExists(errFile);
        return new DumpResult(size[0], HexFormat.of().formatHex(digest.digest()));
    }

    private BackupJob buildJob(CurrentUser user, Path dir, Path dump, DumpResult result, String pgDumpVersion, Instant now) {
        String generatedAt = DateTimeFormatter.ISO_INSTANT.format(now);
        String pgVersion = jdbc.queryForObject("SHOW server_version", String.class);
        Map<String, Object> migration = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT version, description FROM flyway_schema_history WHERE success = TRUE AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1");
        String lastVersion = rows.isEmpty() ? "desconocida" : String.valueOf(rows.get(0).get("version"));
        migration.put("version", lastVersion);
        migration.put("description", rows.isEmpty() ? null : rows.get(0).get("description"));
        String appVersion = appVersion();

        byte[] guide = RestorationGuide.render(generatedAt, pgVersion, pgDumpVersion, lastVersion, appVersion).getBytes(StandardCharsets.UTF_8);
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("formatVersion", 1);
        manifest.put("generatedAtUtc", generatedAt);
        manifest.put("application", Map.of("name", "easy-finance-backend", "version", appVersion));
        manifest.put("postgres", Map.of("serverVersion", pgVersion, "pgDumpVersion", pgDumpVersion));
        manifest.put("flyway", Map.of("lastMigration", migration));
        List<Map<String, Object>> files = new ArrayList<>();
        files.add(fileEntry(DUMP_ENTRY, result.size(), result.sha256()));
        files.add(fileEntry("RESTAURACION.md", guide.length, sha256Hex(guide)));
        manifest.put("files", files);
        manifest.put("warning", SENSITIVITY_WARNING);
        byte[] manifestBytes;
        try {
            manifestBytes = json.writeValueAsBytes(manifest);
        } catch (IOException ex) {
            throw new BackupFailedException("BACKUP_FAILED", "No se pudo generar el respaldo.");
        }
        String sums = result.sha256() + "  " + DUMP_ENTRY + "\n" + sha256Hex(manifestBytes) + "  MANIFEST.json\n" + sha256Hex(guide) + "  RESTAURACION.md\n";
        String filename = "easy-finance-respaldo-" + DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").withZone(ZoneOffset.UTC).format(now) + ".zip";
        return new BackupJob(this, dir, dump, result, manifestBytes, sums.getBytes(StandardCharsets.UTF_8), guide, filename, lastVersion);
    }

    private static Map<String, Object> fileEntry(String path, long size, String sha) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", path);
        m.put("sizeBytes", size);
        m.put("sha256", sha);
        return m;
    }

    private String appVersion() {
        try (InputStream in = BackupService.class.getResourceAsStream("/META-INF/maven/com.easyfinance/easy-finance-backend/pom.properties")) {
            if (in != null) {
                Properties p = new Properties();
                p.load(in);
                String v = p.getProperty("version");
                if (v != null && !v.isBlank()) {
                    return v;
                }
            }
        } catch (IOException ignored) {
            // cae a la versión del manifiesto
        }
        String impl = BackupService.class.getPackage().getImplementationVersion();
        return impl == null ? "unknown" : impl;
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String sha256Hex(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    // ------------------------------------------------------------------ auditoría

    private void recordGenerated(CurrentUser user, BackupJob job) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("sizeBytes", job.dumpResult().size());
        meta.put("sha256", job.dumpResult().sha256());
        meta.put("lastMigration", job.lastMigration());
        new TransactionTemplate(txManager).executeWithoutResult(s -> audit.record(new AuditEvent("SYSTEM_BACKUP_GENERATED", "SYSTEM_BACKUP", null, null, user.userId(), user.participantId(), meta, null, null)));
    }

    void recordDownloaded(BackupJob job, long zipBytes) {
        CurrentUser user = currentUser.currentUser().orElse(null);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("sizeBytes", job.dumpResult().size());
        meta.put("zipSizeBytes", zipBytes);
        meta.put("sha256", job.dumpResult().sha256());
        new TransactionTemplate(txManager).executeWithoutResult(s -> audit.record(new AuditEvent("SYSTEM_BACKUP_DOWNLOADED", "SYSTEM_BACKUP", null, null,
                user == null ? null : user.userId(), user == null ? null : user.participantId(), meta, null, null)));
    }

    private void recordDenied(CurrentUser user) {
        try {
            new TransactionTemplate(txManager).executeWithoutResult(s -> audit.record(new AuditEvent("SYSTEM_BACKUP_DENIED", "SYSTEM_BACKUP", null, null, user.userId(), user.participantId(), Map.of(), null, null)));
        } catch (RuntimeException ex) {
            log.warn("No se pudo auditar el intento de respaldo no autorizado ({})", ex.getClass().getSimpleName());
        }
    }

    void release() {
        single.release();
    }

    // ------------------------------------------------------------------ ZIP

    /** Respaldo ya generado en disco, listo para transmitirse. {@link #close()} borra el temporal y libera el cupo (idempotente). */
    public static final class BackupJob implements AutoCloseable {
        private final BackupService service;
        private final Path dir;
        private final Path dump;
        private final DumpResult result;
        private final byte[] manifest;
        private final byte[] sums;
        private final byte[] guide;
        private final String filename;
        private final String lastMigration;
        private boolean closed;

        BackupJob(BackupService service, Path dir, Path dump, DumpResult result, byte[] manifest, byte[] sums, byte[] guide, String filename, String lastMigration) {
            this.service = service;
            this.dir = dir;
            this.dump = dump;
            this.result = result;
            this.manifest = manifest;
            this.sums = sums;
            this.guide = guide;
            this.filename = filename;
            this.lastMigration = lastMigration;
        }

        public String filename() {
            return filename;
        }

        DumpResult dumpResult() {
            return result;
        }

        String lastMigration() {
            return lastMigration;
        }

        public Path dumpPath() {
            return dump;
        }

        /** Escribe el ZIP leyendo el volcado del temporal con buffers; al terminar registra {@code SYSTEM_BACKUP_DOWNLOADED}. */
        public void writeTo(OutputStream raw) throws IOException {
            CountingOutputStream out = new CountingOutputStream(raw);
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                putBytes(zip, "MANIFEST.json", manifest);
                putBytes(zip, "SHA256SUMS.txt", sums);
                putBytes(zip, "RESTAURACION.md", guide);
                zip.setLevel(Deflater.NO_COMPRESSION); // el formato -Fc ya viene comprimido
                zip.putNextEntry(new ZipEntry(DUMP_ENTRY));
                try (InputStream in = Files.newInputStream(dump)) {
                    byte[] buf = new byte[BUFFER];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        zip.write(buf, 0, n);
                    }
                }
                zip.closeEntry();
            }
            service.recordDownloaded(this, out.count());
        }

        private static void putBytes(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(bytes);
            zip.closeEntry();
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                BackupTempFiles.deleteQuietly(dir);
            } finally {
                service.release();
            }
        }
    }

    private static final class CountingOutputStream extends OutputStream {
        private final OutputStream delegate;
        private long count;

        CountingOutputStream(OutputStream delegate) {
            this.delegate = delegate;
        }

        long count() {
            return count;
        }

        @Override
        public void write(int b) throws IOException {
            delegate.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            delegate.write(b, off, len);
            count += len;
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }
    }
}
