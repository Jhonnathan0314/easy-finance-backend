package com.easyfinance.imports.application.response;

public record TemplateFile(String filename, String contentType, byte[] content) {
    public static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
}
