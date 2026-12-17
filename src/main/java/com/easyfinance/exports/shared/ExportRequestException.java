package com.easyfinance.exports.shared;

import com.easyfinance.shared.domain.DomainException;

/** Petición de exportación inválida (HTTP 400). */
public class ExportRequestException extends DomainException {

    public ExportRequestException(String code, String message) {
        super(code, message);
    }
}
