package com.easyfinance.imports.application.handler;

import com.easyfinance.catalogs.application.command.CreateCategoryCommand;
import com.easyfinance.catalogs.application.port.in.CreateCategoryPort;
import com.easyfinance.catalogs.application.port.out.CategoryRepositoryPort;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.Category;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.imports.application.ImportContext;
import com.easyfinance.imports.application.support.RowExecution;
import com.easyfinance.imports.application.support.RowReader;
import com.easyfinance.imports.application.support.TemplateTexts;
import com.easyfinance.imports.application.template.ColumnSpec;
import com.easyfinance.imports.application.template.ImportTable;
import com.easyfinance.imports.application.template.TableSpec;
import com.easyfinance.imports.application.template.TemplateSpec;
import com.easyfinance.imports.domain.model.AnalyzedRow;
import com.easyfinance.imports.domain.model.ImportAnalysis;
import com.easyfinance.imports.domain.model.ImportType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class CategoryImportHandler implements ImportHandler {

    static final String NAME = "name";
    static final String TYPE = "type";
    static final String DESCRIPTION = "description";
    static final String STATUS = "status";
    static final String PARENT_ID = "parentId";
    static final String PARENT_NAME = "parentName";

    private static final Map<String, String> TYPES = RowReader.choices(
            "GASTO", "EXPENSE", "EXPENSE", "EXPENSE", "INGRESO", "INCOME", "INCOME", "INCOME");
    private static final Map<String, String> STATUSES = RowReader.choices(
            "ACTIVO", "ACTIVE", "ACTIVE", "ACTIVE", "INACTIVO", "INACTIVE", "INACTIVE", "INACTIVE");

    static final List<ColumnSpec> COLUMNS = List.of(
            ColumnSpec.of(NAME, "Nombre", ColumnSpec.Kind.TEXT).required().example("Mercado")
                    .description("Nombre de la categoría. No puede repetirse entre categorías hermanas del mismo tipo.").build(),
            ColumnSpec.of(TYPE, "Tipo", ColumnSpec.Kind.TEXT).required().example("GASTO").values("GASTO", "INGRESO")
                    .description("GASTO o INGRESO (también se acepta EXPENSE / INCOME).").build(),
            ColumnSpec.of(DESCRIPTION, "Descripción", ColumnSpec.Kind.TEXT).example("Compras del hogar")
                    .description("Texto libre opcional.").aliases("Descripcion").build(),
            ColumnSpec.of(STATUS, "Estado", ColumnSpec.Kind.TEXT).example("ACTIVO").values("ACTIVO", "INACTIVO")
                    .description("ACTIVO (por defecto si queda vacío) o INACTIVO.").build(),
            ColumnSpec.of(PARENT_NAME, "CategoriaPadre", ColumnSpec.Kind.TEXT).catalog("Categorías")
                    .description("Nombre de la categoría padre existente (mismo tipo, activa y sin padre propio). Alternativa a IdCategoriaPadre.")
                    .aliases("Categoría padre", "Categoria padre", "CategoríaPadre").build(),
            ColumnSpec.of(PARENT_ID, "IdCategoriaPadre", ColumnSpec.Kind.INTEGER)
                    .description("Identificador de la categoría padre existente (opcional).").aliases("Id categoría padre").build()
    );

    private final CategoryRepositoryPort categoryRepository;
    private final CreateCategoryPort createCategoryPort;

    public CategoryImportHandler(CategoryRepositoryPort categoryRepository, CreateCategoryPort createCategoryPort) {
        this.categoryRepository = categoryRepository;
        this.createCategoryPort = createCategoryPort;
    }

    @Override
    public ImportType type() {
        return ImportType.CATEGORIES;
    }

    @Override
    public TableSpec tableSpec() {
        return new TableSpec(COLUMNS, List.of("Categorias", "Categorías"));
    }

    @Override
    public TemplateSpec template(ImportContext ctx) {
        List<String> names = new ArrayList<>();
        categoryRepository.findActiveExpenseByAccountId(ctx.accountId()).stream().filter(c -> c.parentCategoryId() == null).forEach(c -> names.add(c.name()));
        categoryRepository.findActiveIncomeByAccountId(ctx.accountId()).stream().filter(c -> c.parentCategoryId() == null).forEach(c -> names.add(c.name()));
        return new TemplateSpec("easy-finance-plantilla-categorias.xlsx", "Importación de categorías",
                TemplateTexts.instructions("Crea categorías de gastos o ingresos en la cuenta (solo administradores).", List.of(
                        "• Una categoría que ya existe (mismo nombre, tipo y padre) se rechaza: no se sobrescribe ni se duplica.",
                        "• Solo hay un nivel de subcategorías: el padre debe ser una categoría sin padre.",
                        "• Una subcategoría puede apuntar a un padre por nombre (CategoriaPadre) o por identificador (IdCategoriaPadre). El padre debe existir ANTES de importar: no puede crearse en el mismo archivo.")),
                COLUMNS,
                List.of(List.of("Mercado", "GASTO", "Compras del hogar", "ACTIVO", "", "")),
                Map.of("Categorías", names.stream().sorted().distinct().toList()));
    }

    @Override
    public ImportAnalysis analyze(ImportContext ctx, ImportTable table) {
        List<AnalyzedRow> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ImportTable.Row tableRow : table.rows()) {
            RowReader row = new RowReader(tableRow, COLUMNS);
            String name = row.requiredText(NAME);
            String typeName = row.choice(TYPE, true, TYPES);
            String description = row.text(DESCRIPTION);
            String status = row.isBlank(STATUS) ? "ACTIVE" : row.choice(STATUS, false, STATUSES);
            CategoryType type = typeName == null ? null : CategoryType.valueOf(typeName);
            Long parentId = parent(row, ctx, type);
            if (name != null && name.length() > 120) {
                row.error(NAME, "TEXT_TOO_LONG", "supera los 120 caracteres permitidos.");
            }
            if (!row.hasErrors()) {
                String normalized = name.trim().toLowerCase(Locale.ROOT);
                if (!seen.add(type + "|" + (parentId == null ? 0 : parentId) + "|" + normalized)) {
                    row.error(NAME, "CATEGORY_DUPLICATED_IN_FILE", "la categoría «" + name + "» está repetida en el archivo (mismo tipo y padre).");
                } else if (categoryRepository.existsActiveSibling(ctx.accountId(), parentId, type, normalized)) {
                    row.error(NAME, "CATEGORY_ALREADY_EXISTS", "la categoría «" + name + "» ya existe; no se sobrescribe.");
                }
            }
            rows.add(new AnalyzedRow(row.rowNumber(), row.errors(), row.warnings(), row.values(),
                    row.hasErrors() ? null : new Payload(name.trim(), parentId, description, type, status)));
        }
        return new ImportAnalysis(rows, null);
    }

    private Long parent(RowReader row, ImportContext ctx, CategoryType type) {
        Integer id = row.isBlank(PARENT_ID) ? null : row.integer(PARENT_ID, false, 1, Integer.MAX_VALUE);
        String parentName = row.text(PARENT_NAME);
        if (id == null && parentName == null) {
            return null;
        }
        if (type == null) {
            return null;
        }
        Category parent = null;
        if (id != null) {
            parent = categoryRepository.findByAccountIdAndId(ctx.accountId(), id.longValue()).orElse(null);
            if (parent == null) {
                row.error(PARENT_ID, "CATEGORY_PARENT_NOT_FOUND", "la categoría padre con identificador " + id + " no existe en esta cuenta.");
                return null;
            }
            if (parentName != null && !parent.name().trim().equalsIgnoreCase(parentName.trim())) {
                row.error(PARENT_NAME, "CATEGORY_PARENT_MISMATCH", "«" + parentName + "» no coincide con la categoría de IdCategoriaPadre (" + parent.name() + ").");
                return null;
            }
        } else {
            parent = categoryRepository.findByAccountIdAndTypeAndNormalizedName(ctx.accountId(), type, parentName.trim().toLowerCase(Locale.ROOT)).orElse(null);
            if (parent == null) {
                row.error(PARENT_NAME, "CATEGORY_PARENT_NOT_FOUND", "la categoría padre «" + parentName + "» no existe para el tipo indicado.");
                return null;
            }
        }
        if (parent.status() != CatalogStatus.ACTIVE) {
            row.error(PARENT_NAME, "CATEGORY_PARENT_INACTIVE", "la categoría padre está inactiva.");
            return null;
        }
        if (parent.type() != type) {
            row.error(PARENT_NAME, "CATEGORY_PARENT_TYPE_MISMATCH", "la categoría padre debe ser del mismo tipo.");
            return null;
        }
        if (parent.parentCategoryId() != null) {
            row.error(PARENT_NAME, "CATEGORY_PARENT_TOO_DEEP", "la categoría padre ya es una subcategoría; solo se permite un nivel.");
            return null;
        }
        row.display(PARENT_NAME, parent.name());
        return parent.id();
    }

    @Override
    public Execution execute(ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows) {
        List<Long> ids = new ArrayList<>();
        for (AnalyzedRow row : rows) {
            Payload p = (Payload) row.payload();
            ids.add(RowExecution.run(row.rowNumber(), () -> {
                var created = createCategoryPort.createCategory(new CreateCategoryCommand(ctx.accountId(), p.parentId(), p.name(), p.description(), p.type()));
                if ("INACTIVE".equals(p.status())) {
                    categoryRepository.findByAccountIdAndId(ctx.accountId(), created.id()).ifPresent(c -> categoryRepository.save(c.deactivate()));
                }
                return created.id();
            }));
        }
        return new Execution(ids.size(), Map.of("categoryIds", ids));
    }

    private record Payload(String name, Long parentId, String description, CategoryType type, String status) {
    }
}
