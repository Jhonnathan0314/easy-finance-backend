package com.easyfinance.exports.shared;

import com.easyfinance.shared.domain.DomainException;

/** Fallo al generar el respaldo (HTTP 500, o 504 si se agotó el tiempo). El mensaje nunca incluye la salida de pg_dump ni credenciales. */
public class BackupFailedException extends DomainException {

    private final boolean timeout;

    public BackupFailedException(String code, String message) {
        this(code, message, false);
    }

    public BackupFailedException(String code, String message, boolean timeout) {
        super(code, message);
        this.timeout = timeout;
    }

    public boolean timeout() {
        return timeout;
    }
}
