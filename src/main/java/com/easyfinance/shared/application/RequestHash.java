package com.easyfinance.shared.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class RequestHash {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private RequestHash() { }
    public static String of(Object command) {
        try {
            byte[] canonical = JSON.writeValueAsBytes(command);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (Exception ex) {
            throw new IllegalStateException("Could not hash idempotent request.", ex);
        }
    }
}
