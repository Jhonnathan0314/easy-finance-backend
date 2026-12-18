package com.easyfinance.imports.application;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.imports.application.handler.ImportHandler;
import com.easyfinance.imports.application.port.in.ImportBatchPort;
import com.easyfinance.imports.application.port.out.ImportBatchRepositoryPort;
import com.easyfinance.imports.application.port.out.ImportFileGuardPort;
import com.easyfinance.imports.application.port.out.ImportSheetReaderPort;
import com.easyfinance.imports.application.port.out.ImportTemplateWriterPort;
import com.easyfinance.imports.application.response.ImportBatchView;
import com.easyfinance.imports.application.response.TemplateFile;
import com.easyfinance.imports.application.template.ImportTable;
import com.easyfinance.imports.application.template.TemplateSpec;
import com.easyfinance.imports.domain.model.AnalyzedRow;
import com.easyfinance.imports.domain.model.ImportAnalysis;
import com.easyfinance.imports.domain.model.ImportBatch;
import com.easyfinance.imports.domain.model.ImportBatchStatus;
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.easyfinance.shared.infrastructure.lock.AccountWriteLock;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Motor de importaciones: autorización por tipo, validación del archivo (extensión, firma OOXML, límites), lote persistido con vista previa,
 * rechazo de archivo ya importado, confirmación idempotente, atómica y serializada por cuenta, y auditoría. La lógica específica de cada tipo
 * vive en un {@link ImportHandler} que reutiliza los casos de uso existentes de los demás módulos.
 *
 * <p><b>Semántica de la confirmación (todo-o-nada con omisión explícita).</b> Al confirmar se revalida el archivo contra el estado actual de la cuenta
 * (puede diferir del de la vista previa: un catálogo se inactivó, una deuda se pagó, etc.).
 * <ul>
 *   <li>Con {@code omitInvalidRows=false} (por defecto) NINGUNA fila se omite: si alguna es inválida ahora, falla con {@code IMPORT_HAS_INVALID_ROWS}
 *       y no se persiste nada, incluidas las filas que eran válidas en la vista previa.</li>
 *   <li>Con {@code omitInvalidRows=true} las filas inválidas se omiten y el resto se importa de forma atómica. {@code result.imported} = filas creadas;
 *       {@code result.omitted} = filas inválidas ya en la vista previa y que siguen inválidas; {@code result.rejected} = filas que eran válidas en la vista
 *       previa y dejaron de serlo al revalidar (se omiten solo por la autorización explícita). Siempre imported + omitted + rejected = filas del archivo.</li>
 *   <li>Cualquier fallo al ejecutar una fila revierte todo el lote ({@code IMPORT_CONFIRMATION_FAILED}); nunca hay importación parcial por error.</li>
 * </ul>
 */
@Service
public class ImportBatchUseCase implements ImportBatchPort {

    private static final TypeReference<List<ImportBatchView.RowView>> ROW_LIST = new TypeReference<>() { };

    private final Map<ImportType, ImportHandler> handlers = new EnumMap<>(ImportType.class);
    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final ImportBatchRepositoryPort repository;
    private final ImportSheetReaderPort reader;
    private final ImportTemplateWriterPort templateWriter;
    private final ImportFileGuardPort fileGuard;
    private final AccountWriteLock accountWriteLock;
    private final AuditEventPort audit;
    private final ObjectMapper mapper;
    private final Environment environment;
    private final Duration batchTtl;

    public ImportBatchUseCase(
            List<ImportHandler> handlerList,
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService authorization,
            ImportBatchRepositoryPort repository,
            ImportSheetReaderPort reader,
            ImportTemplateWriterPort templateWriter,
            ImportFileGuardPort fileGuard,
            AccountWriteLock accountWriteLock,
            AuditEventPort audit,
            ObjectMapper mapper,
            Environment environment,
            @Value("${easy-finance.imports.batch-ttl:PT24H}") Duration batchTtl
    ) {
        handlerList.forEach(handler -> handlers.put(handler.type(), handler));
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.repository = repository;
        this.reader = reader;
        this.templateWriter = templateWriter;
        this.fileGuard = fileGuard;
        this.accountWriteLock = accountWriteLock;
        this.audit = audit;
        this.mapper = mapper;
        this.environment = environment;
        this.batchTtl = batchTtl;
    }

    @Override
    @Transactional(readOnly = true)
    public TemplateFile template(Long accountId, ImportType type) {
        CurrentUser user = currentUser();
        AccountAccess access = type.adminOnly()
                ? authorization.requireActiveAdminForActiveAccount(accountId, user.participantId())
                : authorization.requireActiveMember(accountId, user.participantId());
        TemplateSpec spec = handler(type).template(new ImportContext(accountId, access, user));
        return new TemplateFile(spec.fileName(), TemplateFile.XLSX, templateWriter.write(spec));
    }

    @Override
    @Transactional
    public ImportBatchView preview(PreviewCommand command) {
        CurrentUser user = currentUser();
        AccountAccess access = activeAccess(command.accountId(), command.type(), user);
        byte[] content = validateFile(command);
        fileGuard.verify(content);
        ImportHandler handler = handler(command.type());
        ImportContext ctx = new ImportContext(command.accountId(), access, user);
        ImportTable table = reader.read(content, handler.tableSpec(), maxRows(command.type()));
        if (table.rows().isEmpty()) {
            throw new BusinessRuleViolationException("IMPORT_EMPTY_FILE", "El archivo no contiene filas con datos en la hoja «Plantilla».");
        }
        ImportAnalysis analysis = handler.analyze(ctx, table);
        String sha = sha256(content);
        List<ImportBatchView.RowView> rows = analysis.rows().stream().map(ImportBatchUseCase::toRowView).toList();
        Instant now = Instant.now();
        ImportBatch saved = repository.insert(new ImportBatch(null, command.accountId(), command.type(), command.fileName(), sha, ImportBatchStatus.PREVIEW,
                content, user.userId(), now, now.plus(batchTtl), null, null, null, null, rows.size(), (int) analysis.validCount(),
                (int) analysis.invalidCount(), (int) analysis.possibleDuplicateCount(), json(rows), null));
        return toView(saved, rows, alreadyImported(saved));
    }

    @Override
    @Transactional
    public ImportBatchView confirm(ConfirmCommand command) {
        CurrentUser user = currentUser();
        AccountAccess access = activeAccess(command.accountId(), command.type(), user);
        String key = requireKey(command.idempotencyKey());
        accountWriteLock.lockWrite(command.accountId());
        ImportBatch batch = repository.findForUpdate(command.accountId(), command.type(), command.batchId())
                .orElseThrow(() -> new NotFoundException("IMPORT_BATCH_NOT_FOUND", "El lote de importación no existe."));
        String requestHash = sha256((batch.id() + "|" + command.acceptPossibleDuplicates() + "|" + command.omitInvalidRows()).getBytes(StandardCharsets.UTF_8));

        if (batch.status() == ImportBatchStatus.CONFIRMED) {
            if (key.equals(batch.idempotencyKey())) {
                if (!requestHash.equals(batch.requestHash())) {
                    throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "La clave de idempotencia ya se usó con opciones distintas para este lote.");
                }
                return toView(batch, storedRows(batch), null);
            }
            throw new ConflictException("IMPORT_BATCH_ALREADY_CONFIRMED", "Este lote ya fue confirmado; no se puede confirmar de nuevo.");
        }
        if (batch.status() == ImportBatchStatus.EXPIRED || (batch.expiresAt() != null && !batch.expiresAt().isAfter(Instant.now()))) {
            throw new ConflictException("IMPORT_BATCH_EXPIRED", "El lote de vista previa caducó; suba el archivo de nuevo.");
        }
        if (repository.idempotencyKeyUsedByOtherBatch(command.accountId(), key, batch.id())) {
            throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "La clave de idempotencia ya se usó con otro lote.");
        }
        repository.findConfirmedByHash(command.accountId(), command.type(), batch.fileSha256(), batch.id()).ifPresent(previous -> {
            throw new ConflictException("IMPORT_FILE_ALREADY_IMPORTED",
                    "Este mismo archivo ya fue importado el " + previous.confirmedAt() + " (lote " + previous.batchId() + "). No se importa dos veces.");
        });

        ImportHandler handler = handler(command.type());
        ImportContext ctx = new ImportContext(command.accountId(), access, user);
        ImportTable table = reader.read(batch.fileBytes(), handler.tableSpec(), maxRows(command.type()));
        ImportAnalysis analysis = handler.analyze(ctx, table);
        long invalid = analysis.invalidCount();
        java.util.Set<Integer> validInPreview = storedRows(batch).stream().filter(ImportBatchView.RowView::valid).map(ImportBatchView.RowView::rowNumber)
                .collect(java.util.stream.Collectors.toSet());
        long rejected = analysis.rows().stream().filter(r -> !r.valid() && validInPreview.contains(r.rowNumber())).count();
        if (invalid > 0 && !command.omitInvalidRows()) {
            String changed = rejected > 0 ? " (" + rejected + " dejaron de ser válidas desde la vista previa, p. ej. un catálogo cambió)" : "";
            throw new BusinessRuleViolationException("IMPORT_HAS_INVALID_ROWS",
                    "El archivo tiene " + invalid + " fila(s) con errores" + changed + ". Corríjalas o confirme con omitInvalidRows=true para omitirlas. No se guardó nada.");
        }
        long duplicates = analysis.possibleDuplicateCount();
        if (duplicates > 0 && !command.acceptPossibleDuplicates()) {
            throw new ConflictException("IMPORT_POSSIBLE_DUPLICATES_NOT_ACCEPTED",
                    "Hay " + duplicates + " fila(s) que parecen duplicados de registros existentes o del propio archivo. Confirme con acceptPossibleDuplicates=true si son legítimas. No se guardó nada.");
        }
        List<AnalyzedRow> toImport = analysis.rows().stream().filter(AnalyzedRow::valid).toList();
        if (toImport.isEmpty()) {
            throw new BusinessRuleViolationException("IMPORT_NO_VALID_ROWS", "No hay filas válidas para importar.");
        }

        ImportHandler.Execution execution = executeWithoutRequestKey(handler, ctx, analysis, toImport);
        ImportBatchView.Result result = new ImportBatchView.Result(execution.created(), (int) (invalid - rejected), (int) rejected);
        Instant now = Instant.now();
        try {
            repository.markConfirmed(batch.id(), now, user.userId(), key, requestHash, json(result));
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException("IMPORT_FILE_ALREADY_IMPORTED", "Este mismo archivo ya fue importado en la cuenta.");
        }
        audit.record(new AuditEvent("IMPORT_BATCH_CONFIRMED", "IMPORT_BATCH", batch.id(), command.accountId(), user.userId(), user.participantId(),
                auditMetadata(batch, command, analysis, result, execution), null, Map.of("status", "CONFIRMED")));
        ImportBatch confirmed = repository.find(command.accountId(), command.type(), batch.id()).orElseThrow();
        return toView(confirmed, storedRows(confirmed), null);
    }

    @Override
    @Transactional(readOnly = true)
    public ImportBatchView get(Long accountId, ImportType type, Long batchId) {
        CurrentUser user = currentUser();
        if (type.adminOnly()) {
            authorization.requireActiveAdminForActiveAccount(accountId, user.participantId());
        } else {
            authorization.requireActiveMember(accountId, user.participantId());
        }
        ImportBatch batch = repository.find(accountId, type, batchId)
                .orElseThrow(() -> new NotFoundException("IMPORT_BATCH_NOT_FOUND", "El lote de importación no existe."));
        return toView(batch, storedRows(batch), alreadyImported(batch));
    }

    /**
     * Los casos de uso reutilizados reclaman la cabecera Idempotency-Key por operación (hash distinto por fila): con la clave del confirm dos filas
     * chocarían. La idempotencia de la importación es la del lote, así que se suspende la clave de transporte mientras se ejecutan.
     */
    private ImportHandler.Execution executeWithoutRequestKey(ImportHandler handler, ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows) {
        String transportKey = RequestIdempotencyContext.key();
        RequestIdempotencyContext.clear();
        try {
            return handler.execute(ctx, analysis, rows);
        } catch (BusinessRuleViolationException | ConflictException ex) {
            if (ex.code().startsWith("IMPORT_") || ex instanceof ConflictException) {
                throw ex;
            }
            throw new BusinessRuleViolationException("IMPORT_CONFIRMATION_FAILED", "No se pudo confirmar la importación (" + ex.code() + "): " + ex.getMessage() + ". No se guardó nada.", ex);
        } catch (DomainException ex) {
            throw new BusinessRuleViolationException("IMPORT_CONFIRMATION_FAILED", "No se pudo confirmar la importación (" + ex.code() + "): " + ex.getMessage() + ". No se guardó nada.", ex);
        } finally {
            RequestIdempotencyContext.set(transportKey);
        }
    }

    private Map<String, Object> auditMetadata(ImportBatch batch, ConfirmCommand command, ImportAnalysis analysis, ImportBatchView.Result result, ImportHandler.Execution execution) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("importType", batch.type().name());
        metadata.put("fileName", batch.fileName());
        metadata.put("fileSha256", batch.fileSha256());
        metadata.put("totalRows", analysis.rows().size());
        metadata.put("validRows", analysis.validCount());
        metadata.put("invalidRows", analysis.invalidCount());
        metadata.put("possibleDuplicateRows", analysis.possibleDuplicateCount());
        metadata.put("imported", result.imported());
        metadata.put("omitted", result.omitted());
        metadata.put("acceptPossibleDuplicates", command.acceptPossibleDuplicates());
        metadata.put("omitInvalidRows", command.omitInvalidRows());
        execution.details().forEach((name, value) -> {
            if (value instanceof java.util.Collection<?> collection) {
                metadata.put(name + "Count", collection.size());
            } else {
                metadata.put(name, value);
            }
        });
        return metadata;
    }

    private AccountAccess activeAccess(Long accountId, ImportType type, CurrentUser user) {
        return type.adminOnly()
                ? authorization.requireActiveAdminForActiveAccount(accountId, user.participantId())
                : authorization.requireActiveMemberForActiveAccount(accountId, user.participantId());
    }

    private ImportBatchView.AlreadyImported alreadyImported(ImportBatch batch) {
        Optional<ImportBatchRepositoryPort.ConfirmedRef> previous = repository.findConfirmedByHash(batch.accountId(), batch.type(), batch.fileSha256(), batch.id());
        return previous.map(ref -> new ImportBatchView.AlreadyImported(ref.batchId(), ref.confirmedAt())).orElse(null);
    }

    private byte[] validateFile(PreviewCommand command) {
        if (command.content() == null || command.content().length == 0 || command.fileName() == null || command.fileName().isBlank()) {
            throw new BusinessRuleViolationException("IMPORT_FILE_REQUIRED", "Debe adjuntar un archivo .xlsx.");
        }
        if (!command.fileName().toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new BusinessRuleViolationException("IMPORT_FILE_INVALID_TYPE", "Solo se admiten archivos .xlsx.");
        }
        long max = environment.getProperty("easy-finance.imports." + command.type().configKey() + ".max-file-size-bytes", Long.class,
                environment.getProperty("easy-finance.imports.max-file-size-bytes", Long.class, 5_242_880L));
        if (command.sizeBytes() > max || command.content().length > max) {
            throw new BusinessRuleViolationException("IMPORT_FILE_TOO_LARGE", "El archivo supera el tamaño máximo de " + (max / (1024 * 1024)) + " MB.");
        }
        return command.content();
    }

    private int maxRows(ImportType type) {
        return environment.getProperty("easy-finance.imports." + type.configKey() + ".max-rows", Integer.class, type.defaultMaxRows());
    }

    private ImportHandler handler(ImportType type) {
        ImportHandler handler = handlers.get(type);
        if (handler == null) {
            throw new NotFoundException("IMPORT_TYPE_NOT_FOUND", "Tipo de importación no soportado.");
        }
        return handler;
    }

    private static String requireKey(String key) {
        if (key == null || key.isBlank() || key.trim().length() < 8 || key.trim().length() > 100) {
            throw new BusinessRuleViolationException("IDEMPOTENCY_KEY_REQUIRED", "Se requiere la cabecera Idempotency-Key (8 a 100 caracteres).");
        }
        return key.trim();
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private static ImportBatchView.RowView toRowView(AnalyzedRow row) {
        return new ImportBatchView.RowView(row.rowNumber(), row.valid(),
                row.errors().stream().map(e -> new ImportBatchView.ErrorView(e.column(), e.code(), e.message())).toList(),
                row.warnings().stream().map(w -> new ImportBatchView.WarningView(w.code(), w.message())).toList(),
                row.values());
    }

    private ImportBatchView toView(ImportBatch batch, List<ImportBatchView.RowView> rows, ImportBatchView.AlreadyImported already) {
        ImportBatchView.Result result = null;
        if (batch.resultJson() != null) {
            try {
                result = mapper.readValue(batch.resultJson(), ImportBatchView.Result.class);
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Stored import result is not readable.", ex);
            }
        }
        return new ImportBatchView(batch.id(), batch.type().name(), batch.status().name(), batch.fileName(), batch.fileSha256(), batch.createdAt(),
                batch.expiresAt(), batch.totalRows(), batch.validRows(), batch.invalidRows(), batch.possibleDuplicateRows(), already, rows, result);
    }

    private List<ImportBatchView.RowView> storedRows(ImportBatch batch) {
        if (batch.previewRowsJson() == null) {
            return List.of();
        }
        try {
            return mapper.readValue(batch.previewRowsJson(), ROW_LIST);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored import preview is not readable.", ex);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Import payload could not be serialized.", ex);
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
