package com.easyfinance.imports.infrastructure.excel;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HeaderNormalizerTest {

    @Test
    void currentAccentedHeaderAndRequiredSuffixNormalizeToTheSameKey() {
        assertThat(HeaderNormalizer.normalize("Descripción *")).isEqualTo("descripcion");
        assertThat(HeaderNormalizer.normalize("descripcion")).isEqualTo("descripcion");
        assertThat(HeaderNormalizer.normalize("  Año  ")).isEqualTo("ano");
        assertThat(HeaderNormalizer.normalize("Medio-Pago")).isEqualTo(HeaderNormalizer.normalize("MedioPago"));
    }

    @Test
    void mojibakeFromOlderTemplatesIsRepaired() {
        assertThat(HeaderNormalizer.normalize("DescripciÃ³n")).isEqualTo("descripcion");
        assertThat(HeaderNormalizer.normalize("CategorÃ­a")).isEqualTo("categoria");
        assertThat(HeaderNormalizer.normalize("AÃ±o")).isEqualTo("ano");
        // doble codificación (versiones muy antiguas del generador)
        assertThat(HeaderNormalizer.normalize("DescripciÃƒÂ³n")).isEqualTo("descripcion");
        assertThat(HeaderNormalizer.normalize("CategorÃƒÂ­a")).isEqualTo("categoria");
        // algunas herramientas descartan el guion suave y queda «CategorÃa»: lo cubre un alias explícito en las columnas
        assertThat(HeaderNormalizer.normalize("CategorÃa")).isEqualTo("categoraa");
    }

    @Test
    void asciiAndAccentedPeriodHeadersCollapse() {
        assertThat(HeaderNormalizer.normalize("Anio periodo")).isEqualTo("anioperiodo");
        assertThat(HeaderNormalizer.normalize("Año período")).isEqualTo("anoperiodo");
        assertThat(HeaderNormalizer.normalize("Fecha (yyyy-MM-dd)")).isEqualTo("fechayyyymmdd");
    }
}
