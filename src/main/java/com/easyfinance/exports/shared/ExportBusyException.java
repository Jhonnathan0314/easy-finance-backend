package com.easyfinance.exports.shared;

import com.easyfinance.shared.domain.DomainException;

/** Se alcanzó el límite de generaciones simultáneas (HTTP 429 para el informe, 409 para el respaldo). */
public class ExportBusyException extends DomainException {

    private final boolean tooManyRequests;

    public ExportBusyException(String code, String message, boolean tooManyRequests) {
        super(code, message);
        this.tooManyRequests = tooManyRequests;
    }

    public boolean tooManyRequests() {
        return tooManyRequests;
    }
}
