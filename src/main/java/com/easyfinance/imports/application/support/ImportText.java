package com.easyfinance.imports.application.support;

import java.text.Normalizer;
import java.util.Locale;

/** Normalización de textos para comparar (descripciones, nombres, alias). */
public final class ImportText {

    private ImportText() {
    }

    /** minúsculas, sin tildes, espacios colapsados. Para comparar descripciones/nombres. */
    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(value.trim(), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return decomposed.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /** Búsqueda en catálogos: solo minúsculas y recorte (igual que la validación de catálogos de cada módulo). */
    public static String catalogKey(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
