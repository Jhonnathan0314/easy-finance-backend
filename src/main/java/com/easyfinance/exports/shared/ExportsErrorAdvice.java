package com.easyfinance.exports.shared;

import com.easyfinance.exports.backup.BackupController;
import com.easyfinance.exports.report.FinancialReportController;
import com.easyfinance.shared.infrastructure.error.ApiErrorResponse;
import com.easyfinance.shared.infrastructure.observability.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.util.List;

/** Errores propios de Exportaciones con la misma estructura {@link ApiErrorResponse} del resto de la API (no toca el handler global). */
@RestControllerAdvice(assignableTypes = {FinancialReportController.class, BackupController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ExportsErrorAdvice {

    @ExceptionHandler(ExportRequestException.class)
    public ResponseEntity<ApiErrorResponse> badRequest(ExportRequestException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, ex.code(), ex.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> typeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "EXPORT_PARAMETER_INVALID",
                "El parámetro '" + ex.getName() + "' no es válido. Use fechas con formato AAAA-MM-DD.", request);
    }

    @ExceptionHandler(ExportBusyException.class)
    public ResponseEntity<ApiErrorResponse> busy(ExportBusyException ex, HttpServletRequest request) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(ex.tooManyRequests() ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.CONFLICT);
        if (ex.tooManyRequests()) {
            builder.header("Retry-After", "30");
        }
        HttpStatus status = ex.tooManyRequests() ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.CONFLICT;
        return builder.body(body(status, ex.code(), ex.getMessage(), request));
    }

    @ExceptionHandler(BackupFailedException.class)
    public ResponseEntity<ApiErrorResponse> backupFailed(BackupFailedException ex, HttpServletRequest request) {
        return build(ex.timeout() ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.INTERNAL_SERVER_ERROR, ex.code(), ex.getMessage(), request);
    }

    private static ResponseEntity<ApiErrorResponse> build(HttpStatus status, String code, String message, HttpServletRequest request) {
        return ResponseEntity.status(status).body(body(status, code, message, request));
    }

    private static ApiErrorResponse body(HttpStatus status, String code, String message, HttpServletRequest request) {
        return new ApiErrorResponse(Instant.now(), status.value(), status.name(), code, message, request.getRequestURI(),
                MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY), List.of());
    }
}
