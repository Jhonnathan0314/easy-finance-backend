package com.easyfinance.imports.infrastructure.excel;

import com.easyfinance.imports.application.port.out.ImportFileGuardPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Comprueba el formato REAL: firma ZIP «PK\x03\x04», paquete OOXML (existe {@code [Content_Types].xml} y {@code xl/workbook.xml}) y límites de
 * descompresión. Una prueba con POI 5.4.1 mostró que sus valores por defecto (min-inflate-ratio 0,01; tamaño de entrada 4 GB) aceptan un libro de
 * 60 MB descomprimidos (222 000 filas) desde 1,6 MB comprimidos, por eso se añade el tope de tamaño descomprimido total y de nº de entradas.
 */
@Component
public class OoxmlFileGuard implements ImportFileGuardPort {

    private final long maxUncompressedBytes;
    private final int maxEntries;

    public OoxmlFileGuard(
            @Value("${easy-finance.imports.max-uncompressed-bytes:20971520}") long maxUncompressedBytes,
            @Value("${easy-finance.imports.max-zip-entries:300}") int maxEntries
    ) {
        this.maxUncompressedBytes = maxUncompressedBytes;
        this.maxEntries = maxEntries;
    }

    @Override
    public void verify(byte[] content) {
        if (content == null || content.length < 4 || content[0] != 'P' || content[1] != 'K' || content[2] != 3 || content[3] != 4) {
            throw new BusinessRuleViolationException("IMPORT_FILE_INVALID_TYPE",
                    "El archivo no es un libro de Excel (.xlsx) válido. Si está protegido con contraseña o es un .xls antiguo, guárdelo como .xlsx sin contraseña.");
        }
        boolean contentTypes = false;
        boolean workbook = false;
        long total = 0;
        int entries = 0;
        Set<String> names = new HashSet<>();
        byte[] buffer = new byte[16384];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > maxEntries) {
                    throw tooBig("tiene demasiadas entradas internas");
                }
                String name = entry.getName();
                if (name.contains("..") || name.startsWith("/") || name.contains("\\")) {
                    throw new BusinessRuleViolationException("IMPORT_FILE_INVALID_TYPE", "El archivo contiene rutas internas no permitidas.");
                }
                if (!names.add(name)) {
                    throw new BusinessRuleViolationException("IMPORT_FILE_INVALID_TYPE", "El archivo contiene entradas duplicadas y no es un .xlsx válido.");
                }
                contentTypes |= "[Content_Types].xml".equals(name);
                workbook |= "xl/workbook.xml".equals(name);
                int read;
                while ((read = zip.read(buffer)) != -1) {
                    total += read;
                    if (total > maxUncompressedBytes) {
                        throw tooBig("ocupa más de " + (maxUncompressedBytes / (1024 * 1024)) + " MB descomprimido");
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof BusinessRuleViolationException violation) {
                throw violation;
            }
            throw new BusinessRuleViolationException("IMPORT_FILE_CORRUPT", "El archivo está dañado o no es un .xlsx legible.", ex);
        }
        if (!contentTypes || !workbook) {
            throw new BusinessRuleViolationException("IMPORT_FILE_INVALID_TYPE", "El archivo es un ZIP pero no un libro de Excel (.xlsx): falta la estructura OOXML.");
        }
    }

    private static BusinessRuleViolationException tooBig(String reason) {
        return new BusinessRuleViolationException("IMPORT_FILE_TOO_LARGE_UNCOMPRESSED", "El archivo se rechaza por seguridad: " + reason + ".");
    }
}
