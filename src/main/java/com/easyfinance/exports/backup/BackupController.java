package com.easyfinance.exports.backup;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/** Respaldo completo del sistema: estado y descarga (solo rol global SUPER_ADMIN, deshabilitado por defecto). */
@RestController
@RequestMapping("/api/v1/system/backup")
public class BackupController {

    private final BackupService service;

    public BackupController(BackupService service) {
        this.service = service;
    }

    @Operation(summary = "Estado del respaldo completo para el usuario actual")
    @GetMapping("/status")
    public BackupService.Status status() {
        return service.status();
    }

    @Operation(summary = "Descarga el respaldo completo (ZIP con volcado de PostgreSQL, manifiesto, sumas y guía de restauración)")
    @GetMapping("/download")
    public void download(HttpServletResponse response) throws IOException {
        try (BackupService.BackupJob job = service.prepare()) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(job.filename()).build().toString());
            response.setHeader("Cache-Control", "no-store");
            job.writeTo(response.getOutputStream());
        }
    }
}
