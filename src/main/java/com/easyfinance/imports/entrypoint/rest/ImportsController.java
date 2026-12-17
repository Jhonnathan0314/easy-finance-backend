package com.easyfinance.imports.entrypoint.rest;

import com.easyfinance.imports.application.port.in.ImportBatchPort;
import com.easyfinance.imports.application.response.ImportBatchView;
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.imports.entrypoint.rest.dto.ConfirmImportRequest;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Contrato único de importaciones. {@code type} = expenses | incomes | debts | categories | payment-methods; el presupuesto anual usa
 * {@code budgets/annual}. Plantilla, vista previa (persiste un lote), confirmación idempotente del lote y consulta del lote.
 */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/imports")
public class ImportsController {

    private static final String BUDGETS_PATH = "budgets/annual";

    private final ImportBatchPort importBatchPort;

    public ImportsController(ImportBatchPort importBatchPort) {
        this.importBatchPort = importBatchPort;
    }

    @GetMapping({"/{type}/template", "/" + BUDGETS_PATH + "/template"})
    public ResponseEntity<ByteArrayResource> template(@PathVariable Long accountId, @PathVariable(required = false) String type) {
        var template = importBatchPort.template(accountId, resolve(type));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(template.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(template.filename()).build().toString())
                .contentLength(template.content().length)
                .body(new ByteArrayResource(template.content()));
    }

    @PostMapping(path = {"/{type}/preview", "/" + BUDGETS_PATH + "/preview"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportBatchView preview(@PathVariable Long accountId, @PathVariable(required = false) String type,
                                   @RequestPart(value = "file", required = false) MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new BusinessRuleViolationException("IMPORT_FILE_REQUIRED", "Debe adjuntar un archivo .xlsx.");
        }
        return importBatchPort.preview(new ImportBatchPort.PreviewCommand(accountId, resolve(type), file.getOriginalFilename(), file.getSize(), file.getBytes()));
    }

    @PostMapping({"/{type}/batches/{batchId}/confirm", "/" + BUDGETS_PATH + "/batches/{batchId}/confirm"})
    public ImportBatchView confirm(@PathVariable Long accountId, @PathVariable(required = false) String type, @PathVariable Long batchId,
                                   @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                   @RequestBody(required = false) ConfirmImportRequest body) {
        return importBatchPort.confirm(new ImportBatchPort.ConfirmCommand(accountId, resolve(type), batchId,
                body != null && Boolean.TRUE.equals(body.acceptPossibleDuplicates()),
                body != null && Boolean.TRUE.equals(body.omitInvalidRows()), idempotencyKey));
    }

    @GetMapping({"/{type}/batches/{batchId}", "/" + BUDGETS_PATH + "/batches/{batchId}"})
    public ImportBatchView get(@PathVariable Long accountId, @PathVariable(required = false) String type, @PathVariable Long batchId) {
        return importBatchPort.get(accountId, resolve(type), batchId);
    }

    private static ImportType resolve(String type) {
        if (type == null) {
            return ImportType.BUDGETS;
        }
        return ImportType.fromPath(type).filter(t -> t != ImportType.BUDGETS)
                .orElseThrow(() -> new NotFoundException("IMPORT_TYPE_NOT_FOUND", "Tipo de importación no soportado."));
    }
}
