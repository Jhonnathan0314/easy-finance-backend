package com.easyfinance.imports.infrastructure.excel;

import com.easyfinance.imports.application.template.AnnualBudgetImportTemplateData;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApachePoiBudgetImportTemplateGeneratorTest {

    private final ApachePoiBudgetImportTemplateGenerator generator = new ApachePoiBudgetImportTemplateGenerator();

    @Test
    void generatesTemplateWithExpectedHeadersAndValues() throws Exception {
        byte[] content = generator.generate(new AnnualBudgetImportTemplateData(
                List.of("Mercado", "Servicios"),
                List.of("Ana Finance <ana@example.com>")
        ));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            var budgetSheet = workbook.getSheet("PresupuestoAnual");
            assertThat(budgetSheet).isNotNull();
            assertThat(budgetSheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Año");
            assertThat(budgetSheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("Mes");
            assertThat(budgetSheet.getRow(0).getCell(2).getStringCellValue()).isEqualTo("NombrePresupuesto");
            assertThat(budgetSheet.getRow(0).getCell(3).getStringCellValue()).isEqualTo("Categoria");
            assertThat(budgetSheet.getRow(0).getCell(4).getStringCellValue()).isEqualTo("NombreSubpresupuesto");
            assertThat(budgetSheet.getRow(0).getCell(5).getStringCellValue()).isEqualTo("Valor");
            assertThat(budgetSheet.getRow(0).getCell(6).getStringCellValue()).isEqualTo("Estado");
            assertThat(budgetSheet.getRow(0).getCell(7).getStringCellValue()).isEqualTo("Participante");
            assertThat(budgetSheet.getRow(0).getLastCellNum()).isEqualTo((short) 8);

            var valuesSheet = workbook.getSheet("Valores");
            assertThat(valuesSheet).isNotNull();
            assertThat(valuesSheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("Todos");
            assertThat(valuesSheet.getRow(2).getCell(0).getStringCellValue()).isEqualTo("Enero");
            assertThat(valuesSheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo("Mercado");
            assertThat(valuesSheet.getRow(2).getCell(2).getStringCellValue()).isEqualTo("Servicios");
            assertThat(valuesSheet.getRow(1).getCell(6).getStringCellValue()).isEqualTo("Ana Finance <ana@example.com>");
            assertThat(budgetSheet.getDataValidations()).hasSizeGreaterThanOrEqualTo(3);
        }
    }

    @Test
    void placesEachDropdownOnItsOwnColumnAndNeverOnEstado() throws Exception {
        byte[] content = generator.generate(new AnnualBudgetImportTemplateData(List.of("Mercado"), List.of("Ana Finance <ana@example.com>")));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            var budgetSheet = workbook.getSheet("PresupuestoAnual");
            Map<Integer, String> listByColumn = new HashMap<>();
            for (DataValidation validation : budgetSheet.getDataValidations()) {
                for (var region : validation.getRegions().getCellRangeAddresses()) {
                    for (int column = region.getFirstColumn(); column <= region.getLastColumn(); column++) {
                        listByColumn.put(column, validation.getValidationConstraint().getFormula1());
                    }
                }
            }

            assertThat(listByColumn.get(1)).isEqualTo("MesesPresupuesto");
            assertThat(listByColumn.get(3)).isEqualTo("CategoriasPresupuesto");
            assertThat(listByColumn.get(7)).isEqualTo("ParticipantesPresupuesto");
            assertThat(listByColumn).doesNotContainKey(6);
            assertThat(listByColumn).hasSize(3);
        }
    }
}
