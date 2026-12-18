package com.easyfinance.imports.application.support;

import java.util.ArrayList;
import java.util.List;

/** Texto común de la hoja «Instrucciones». */
public final class TemplateTexts {

    private TemplateTexts() {
    }

    public static List<String> instructions(String intro, List<String> specific) {
        List<String> lines = new ArrayList<>();
        lines.add(intro);
        lines.add("");
        lines.add("Cómo diligenciar");
        lines.add("1. Escriba una fila por registro en la hoja «Plantilla», empezando en la fila 2. No cambie, mueva ni elimine las cabeceras.");
        lines.add("2. Las columnas marcadas con « *» son obligatorias; el resto son opcionales y pueden quedar vacías.");
        lines.add("3. La hoja «Ejemplo» muestra filas de muestra: NO se importan. Copie el formato, no la hoja.");
        lines.add("4. Las listas desplegables toman sus valores de la hoja oculta «Valores» (catálogos vigentes de esta cuenta). Si cambia los catálogos, descargue la plantilla de nuevo.");
        lines.add("5. No use fórmulas: escriba directamente el valor. Las filas con fórmulas se rechazan.");
        lines.add("");
        lines.add("Formatos");
        lines.add("• Fechas: aaaa-mm-dd (por ejemplo 2026-03-15) o una fecha de Excel.");
        lines.add("• Importes: número positivo con punto decimal, sin símbolo de moneda ni separador de miles (por ejemplo 125000.50).");
        lines.add("• Porcentajes: 1.5% o 1.5 (se interpreta como 1,5 %).");
        lines.add("• Los nombres de categorías, medios de pago, participantes, etc. deben coincidir con los de la cuenta (no distingue mayúsculas).");
        if (!specific.isEmpty()) {
            lines.add("");
            lines.add("Reglas de este tipo de importación");
            lines.addAll(specific);
        }
        lines.add("");
        lines.add("Después de cargar el archivo verá una vista previa con los errores por fila y columna. Nada se guarda hasta que confirme el lote.");
        lines.add("Cargar de nuevo el mismo archivo ya confirmado se rechaza; las filas que parezcan registros ya existentes se avisan como «posible duplicado».");
        return lines;
    }
}
