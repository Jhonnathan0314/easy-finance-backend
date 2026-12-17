package com.easyfinance.imports.application.template;

import java.util.List;

/**
 * Definición única de una columna de importación: la usan la plantilla generada (cabecera, formato, lista desplegable,
 * instrucciones) y el lector (resolución por nombre normalizado con alias; nunca por posición).
 *
 * @param key           identificador interno estable
 * @param header        cabecera en español, con tildes/ñ, tal como se escribe en la plantilla (sin el sufijo « *»)
 * @param required      obligatoria
 * @param kind          formato de la celda
 * @param description   texto de la hoja «Instrucciones»
 * @param example       valor de ejemplo (informativo)
 * @param catalog       nombre del catálogo de la hoja «Valores» que alimenta la lista desplegable (o null)
 * @param inlineValues  valores fijos para la lista desplegable cuando no hay catálogo
 * @param aliases       cabeceras antiguas o alternativas aceptadas (se comparan normalizadas)
 */
public record ColumnSpec(
        String key,
        String header,
        boolean required,
        Kind kind,
        String description,
        String example,
        String catalog,
        List<String> inlineValues,
        List<String> aliases
) {
    public enum Kind { TEXT, DATE, AMOUNT, INTEGER, PERCENT }

    public static Builder of(String key, String header, Kind kind) {
        return new Builder(key, header, kind);
    }

    public static final class Builder {
        private final String key;
        private final String header;
        private final Kind kind;
        private boolean required;
        private String description = "";
        private String example = "";
        private String catalog;
        private List<String> inlineValues = List.of();
        private List<String> aliases = List.of();

        private Builder(String key, String header, Kind kind) {
            this.key = key;
            this.header = header;
            this.kind = kind;
        }

        public Builder required() { this.required = true; return this; }
        public Builder description(String value) { this.description = value; return this; }
        public Builder example(String value) { this.example = value; return this; }
        public Builder catalog(String value) { this.catalog = value; return this; }
        public Builder values(String... values) { this.inlineValues = List.of(values); return this; }
        public Builder aliases(String... values) { this.aliases = List.of(values); return this; }

        public ColumnSpec build() {
            return new ColumnSpec(key, header, required, kind, description, example, catalog, inlineValues, aliases);
        }
    }
}
