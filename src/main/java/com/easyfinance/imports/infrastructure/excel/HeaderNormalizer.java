package com.easyfinance.imports.infrastructure.excel;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;

/**
 * Normaliza cabeceras para compararlas por nombre: repara el «mojibake» de plantillas anteriores (UTF-8 leído como Windows-1252, una o dos veces),
 * quita el sufijo de obligatoria « *», tildes, mayúsculas, espacios y signos. «DescripciÃ³n», «Descripción», «descripcion *» -> «descripcion».
 */
public final class HeaderNormalizer {

    private static final Charset CP1252 = Charset.forName("windows-1252");

    private HeaderNormalizer() {
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = repairMojibake(raw.trim()).replace("\u00AD", "").replace("\u200B", "").trim();
        text = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    static String repairMojibake(String text) {
        String current = text;
        for (int i = 0; i < 3; i++) {
            if (!(current.indexOf('Ã') >= 0 || current.indexOf('Â') >= 0)) {
                return current;
            }
            try {
                ByteBuffer bytes = CP1252.newEncoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(current));
                String decoded = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(bytes).toString();
                if (decoded.equals(current)) {
                    return current;
                }
                current = decoded;
            } catch (CharacterCodingException ex) {
                return current;
            }
        }
        return current;
    }
}
