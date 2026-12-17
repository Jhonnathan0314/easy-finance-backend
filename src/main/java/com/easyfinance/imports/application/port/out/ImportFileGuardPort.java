package com.easyfinance.imports.application.port.out;

/** Verifica el formato REAL del archivo (no solo la extensión) y que no sea una bomba de descompresión. */
public interface ImportFileGuardPort {

    /** Lanza {@code IMPORT_FILE_INVALID_TYPE} / {@code IMPORT_FILE_CORRUPT} / {@code IMPORT_FILE_TOO_LARGE_UNCOMPRESSED}. */
    void verify(byte[] content);
}
