package com.easyfinance.imports.application.handler;

import com.easyfinance.budgets.application.port.out.BudgetRepositoryPort;
import com.easyfinance.budgets.application.port.out.SubBudgetRepositoryPort;
import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.budgets.domain.model.SubBudget;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.port.out.CategoryRepositoryPort;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.imports.application.ImportContext;
import com.easyfinance.imports.application.support.ImportText;
import com.easyfinance.imports.application.support.ParticipantResolver;
import com.easyfinance.imports.application.support.RowExecution;
import com.easyfinance.imports.application.support.RowReader;
import com.easyfinance.imports.application.support.TemplateTexts;
import com.easyfinance.imports.application.template.ColumnSpec;
import com.easyfinance.imports.application.template.ImportTable;
import com.easyfinance.imports.application.template.TableSpec;
import com.easyfinance.imports.application.template.TemplateSpec;
import com.easyfinance.imports.domain.model.AnalyzedRow;
import com.easyfinance.imports.domain.model.ImportAnalysis;
import com.easyfinance.imports.domain.model.ImportIssue;
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.Money;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Presupuesto anual: crea los 12 presupuestos del año (con el período operativo vigente de cada mes: mes calendario o ciclo financiero) y sus
 * subpresupuestos manuales. Nunca sobrescribe: si ya existe algún mes del año se rechaza y se informa. No toca los conceptos que provienen de deudas.
 */
@Component
public class BudgetImportHandler implements ImportHandler {

    static final String YEAR = "year";
    static final String MONTH = "month";
    static final String BUDGET_NAME = "budgetName";
    static final String CATEGORY = "category";
    static final String SUB_NAME = "subBudgetName";
    static final String VALUE = "value";
    static final String PARTICIPANT = "participant";

    private static final List<String> MONTH_NAMES = List.of("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre");

    static final List<ColumnSpec> COLUMNS = List.of(
            ColumnSpec.of(YEAR, "Año", ColumnSpec.Kind.INTEGER).required().example("2027")
                    .description("Año del presupuesto (2000-2100). Debe ser el mismo en todas las filas.").aliases("Ano", "Anio", "Año del presupuesto").build(),
            ColumnSpec.of(MONTH, "Mes", ColumnSpec.Kind.TEXT).example("Todos")
                    .values("Todos", "Enero", "Febrero", "Marzo", "Abril", "Mayo", "Junio", "Julio", "Agosto", "Septiembre", "Octubre", "Noviembre", "Diciembre")
                    .description("Todos (por defecto si queda vacío), nombre del mes o número 1-12. Una fila de un mes concreto reemplaza a la fila «Todos» equivalente en ese mes.").build(),
            ColumnSpec.of(BUDGET_NAME, "NombrePresupuesto", ColumnSpec.Kind.TEXT).example("Presupuesto 2027")
                    .description("Nombre de los 12 presupuestos del año. Debe ser el mismo en todas las filas que lo indiquen. Vacío = «Presupuesto <año>».")
                    .aliases("Nombre presupuesto", "Nombre del presupuesto").build(),
            ColumnSpec.of(CATEGORY, "Categoría", ColumnSpec.Kind.TEXT).required().example("Alimentación").catalog("Categorías de gasto")
                    .description("Categoría de tipo GASTO activa.").aliases("Categoria", "Categoraa").build(),
            ColumnSpec.of(SUB_NAME, "NombreSubpresupuesto", ColumnSpec.Kind.TEXT).required().example("Mercado")
                    .description("Concepto (subpresupuesto), máx. 150 caracteres.").aliases("Nombre subpresupuesto", "Concepto", "Nombre del subpresupuesto").build(),
            ColumnSpec.of(VALUE, "Valor", ColumnSpec.Kind.AMOUNT).required().example("800000").description("Importe planeado mayor que 0.").aliases("Monto", "Valor planeado").build(),
            ColumnSpec.of(PARTICIPANT, "Participante", ColumnSpec.Kind.TEXT).catalog("Participantes")
                    .description("Participante del subpresupuesto (opcional; vacío = general).").build()
    );

    private final CatalogValidationPort catalogValidationPort;
    private final CategoryRepositoryPort categoryRepository;
    private final ParticipantResolver participantResolver;
    private final BudgetRepositoryPort budgetRepository;
    private final SubBudgetRepositoryPort subBudgetRepository;
    private final PeriodResolutionService periodResolution;

    public BudgetImportHandler(
            CatalogValidationPort catalogValidationPort,
            CategoryRepositoryPort categoryRepository,
            ParticipantResolver participantResolver,
            BudgetRepositoryPort budgetRepository,
            SubBudgetRepositoryPort subBudgetRepository,
            PeriodResolutionService periodResolution
    ) {
        this.catalogValidationPort = catalogValidationPort;
        this.categoryRepository = categoryRepository;
        this.participantResolver = participantResolver;
        this.budgetRepository = budgetRepository;
        this.subBudgetRepository = subBudgetRepository;
        this.periodResolution = periodResolution;
    }

    @Override
    public ImportType type() {
        return ImportType.BUDGETS;
    }

    @Override
    public TableSpec tableSpec() {
        return new TableSpec(COLUMNS, List.of("PresupuestoAnual", "Presupuesto anual"));
    }

    @Override
    public TemplateSpec template(ImportContext ctx) {
        Map<String, List<String>> catalogs = new LinkedHashMap<>();
        catalogs.put("Categorías de gasto", categoryRepository.findActiveExpenseByAccountId(ctx.accountId()).stream().map(c -> c.name()).toList());
        catalogs.put("Participantes", participantResolver.catalog(ctx.accountId()).labels());
        return new TemplateSpec("easy-finance-plantilla-presupuesto-anual.xlsx", "Importación de presupuesto anual",
                TemplateTexts.instructions("Crea los 12 presupuestos de un año con sus subpresupuestos (solo administradores).", List.of(
                        "• Un archivo = un año. Si ya existe algún mes de ese año o se solapa con un presupuesto existente, la importación se rechaza: nunca se sobrescribe.",
                        "• Los meses usan el período vigente de la cuenta (mes calendario o ciclo financiero).",
                        "• Mes = «Todos» aplica la fila a los 12 meses; una fila con un mes concreto reemplaza a la de «Todos» con la misma categoría, concepto y participante.",
                        "• Los conceptos que provienen de deudas los genera el módulo de deudas: no los incluya aquí.")),
                COLUMNS,
                List.of(List.of("2027", "Todos", "Presupuesto 2027", "Alimentación", "Mercado", "800000", ""),
                        List.of("2027", "Diciembre", "", "Alimentación", "Mercado", "1200000", "")),
                catalogs);
    }

    @Override
    public ImportAnalysis analyze(ImportContext ctx, ImportTable table) {
        ParticipantResolver.Catalog participants = participantResolver.catalog(ctx.accountId());
        List<RowReader> readers = new ArrayList<>();
        List<Payload> payloads = new ArrayList<>();
        Integer year = null;
        String budgetName = null;
        Map<Key, Payload> baseKeys = new HashMap<>();
        Map<Integer, Map<Key, Payload>> monthKeys = new HashMap<>();
        for (int m = 1; m <= 12; m++) {
            monthKeys.put(m, new HashMap<>());
        }
        for (ImportTable.Row tableRow : table.rows()) {
            RowReader row = new RowReader(tableRow, COLUMNS);
            Integer rowYear = row.integer(YEAR, true, 2000, 2100);
            Integer month = month(row);
            String name = row.text(BUDGET_NAME);
            String categoryName = row.requiredText(CATEGORY);
            String subName = row.requiredText(SUB_NAME);
            BigDecimal value = row.amount(VALUE, true);
            if (rowYear != null) {
                if (year == null) {
                    year = rowYear;
                } else if (!Objects.equals(year, rowYear)) {
                    row.error(YEAR, "ANNUAL_BUDGET_YEAR_MISMATCH", "todas las filas deben tener el mismo año (el archivo empezó con " + year + ").");
                }
            }
            if (name != null) {
                if (budgetName == null) {
                    budgetName = name;
                } else if (!budgetName.equals(name)) {
                    row.error(BUDGET_NAME, "ANNUAL_BUDGET_NAME_MISMATCH", "el nombre del presupuesto debe ser el mismo en todo el archivo («" + budgetName + "»).");
                }
            }
            if (subName != null && subName.length() > 150) {
                row.error(SUB_NAME, "TEXT_TOO_LONG", "supera los 150 caracteres permitidos.");
            }
            Long categoryId = null;
            if (categoryName != null) {
                var found = catalogValidationPort.findCategoryForValidation(ctx.accountId(), ImportText.catalogKey(categoryName));
                if (found.isEmpty() || found.get().status() != CatalogStatus.ACTIVE) {
                    row.error(CATEGORY, "CATEGORY_NOT_FOUND", "la categoría «" + categoryName + "» no existe en la cuenta o está inactiva.");
                } else if (found.get().type() != CategoryType.EXPENSE) {
                    row.error(CATEGORY, "CATEGORY_INVALID_TYPE", "la categoría «" + categoryName + "» no es de tipo GASTO.");
                } else {
                    categoryId = found.get().id();
                }
            }
            ParticipantResolver.Resolution participant = participantResolver.resolve(row, PARTICIPANT, ctx.access(), participants, true);
            Payload payload = null;
            if (!row.hasErrors()) {
                payload = new Payload(row.rowNumber(), subName.trim(), categoryId, participant.participantId(), value, month);
                Key key = new Key(categoryId, ImportText.catalogKey(subName), participant.participantId());
                if (month == null) {
                    if (baseKeys.putIfAbsent(key, payload) != null) {
                        row.error(SUB_NAME, "ANNUAL_BUDGET_DUPLICATED_IN_FILE", "fila duplicada para Mes = Todos con la misma categoría, concepto y participante.");
                        payload = null;
                    }
                } else if (monthKeys.get(month).putIfAbsent(key, payload) != null) {
                    row.error(SUB_NAME, "ANNUAL_BUDGET_DUPLICATED_IN_FILE", "fila duplicada para el mismo mes con la misma categoría, concepto y participante.");
                    payload = null;
                }
            }
            readers.add(row);
            payloads.add(payload);
        }
        if (year != null) {
            addYearLevelError(ctx, year, readers);
        }
        List<AnalyzedRow> rows = new ArrayList<>();
        for (int i = 0; i < readers.size(); i++) {
            RowReader r = readers.get(i);
            rows.add(new AnalyzedRow(r.rowNumber(), r.errors(), r.warnings(), r.values(), r.hasErrors() ? null : payloads.get(i)));
        }
        return new ImportAnalysis(rows, new Context(year, budgetName == null ? (year == null ? null : "Presupuesto " + year) : budgetName));
    }

    /** Mes vacío o «Todos» = null (los 12 meses); si no, 1..12 por nombre o número. */
    private Integer month(RowReader row) {
        String raw = row.text(MONTH);
        if (raw == null || "todos".equals(raw.trim().toLowerCase(java.util.Locale.ROOT))) {
            return null;
        }
        String normalized = ImportText.normalize(raw);
        int byName = MONTH_NAMES.indexOf(normalized);
        if (byName >= 0) {
            return byName + 1;
        }
        try {
            int number = Integer.parseInt(normalized);
            if (number >= 1 && number <= 12) {
                return number;
            }
        } catch (NumberFormatException ignored) {
            // cae al error de abajo
        }
        row.error(MONTH, "INVALID_VALUE", "«" + raw + "» no es un mes válido; use Todos, el nombre del mes o un número de 1 a 12.");
        return null;
    }

    /** Conserva y avisa: si el año ya tiene presupuestos o se solapa con uno existente, todas las filas quedan marcadas y nada se escribe. */
    private void addYearLevelError(ImportContext ctx, Integer year, List<RowReader> readers) {
        String code = null;
        String message = null;
        for (int month = 1; month <= 12; month++) {
            if (budgetRepository.findByAccountIdAndYearAndMonth(ctx.accountId(), year, month).isPresent()) {
                code = "ANNUAL_BUDGET_MONTH_ALREADY_EXISTS";
                message = "ya existe al menos un presupuesto del año " + year + " en la cuenta; el presupuesto anual no sobrescribe presupuestos existentes.";
                break;
            }
        }
        if (code == null) {
            for (ResolvedPeriod period : periods(ctx, year)) {
                if (!budgetRepository.findOverlapping(ctx.accountId(), period.start(), period.end(), null).isEmpty()) {
                    code = "BUDGET_PERIOD_OVERLAP";
                    message = "el período " + period.label() + " se solapa con un presupuesto existente de la cuenta.";
                    break;
                }
            }
        }
        if (code != null) {
            for (RowReader reader : readers) {
                reader.errors().add(new ImportIssue(null, code, "Fila " + reader.rowNumber() + ": " + message));
            }
        }
    }

    private List<ResolvedPeriod> periods(ImportContext ctx, Integer year) {
        return periodResolution.operative(ctx.accountId()).range(YearMonth.of(year, 1), YearMonth.of(year, 12));
    }

    @Override
    public Execution execute(ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows) {
        Context context = (Context) analysis.context();
        Map<Key, Payload> base = new HashMap<>();
        Map<Integer, Map<Key, Payload>> perMonth = new HashMap<>();
        for (int m = 1; m <= 12; m++) {
            perMonth.put(m, new HashMap<>());
        }
        for (AnalyzedRow row : rows) {
            Payload p = (Payload) row.payload();
            Key key = new Key(p.categoryId(), ImportText.catalogKey(p.name()), p.participantId());
            if (p.month() == null) {
                base.put(key, p);
            } else {
                perMonth.get(p.month()).put(key, p);
            }
        }
        List<ResolvedPeriod> periods = periods(ctx, context.year());
        for (ResolvedPeriod period : periods) {
            if (!budgetRepository.findOverlapping(ctx.accountId(), period.start(), period.end(), null).isEmpty()) {
                throw new ConflictException("BUDGET_PERIOD_OVERLAP", "Period " + period.label() + " overlaps an existing budget of the account.");
            }
        }
        int subBudgets = 0;
        List<Long> budgetIds = new ArrayList<>();
        for (int month = 1; month <= 12; month++) {
            ResolvedPeriod period = periods.get(month - 1);
            final int m = month;
            Budget budget = budgetRepository.save(Budget.create(ctx.accountId(), context.year(), m, context.name(),
                    period.type(), period.start(), period.end()).update(context.name(), BudgetStatus.ACTIVE));
            budgetIds.add(budget.id());
            Map<Key, Payload> finalRows = new HashMap<>(base);
            finalRows.putAll(perMonth.get(month));
            for (Payload p : finalRows.values()) {
                RowExecution.run(p.rowNumber(), () -> subBudgetRepository.save(SubBudget.createManual(
                        ctx.accountId(), budget.id(), p.categoryId(), p.participantId(), p.name(), Money.cop(p.value()))));
                subBudgets++;
            }
        }
        return new Execution(subBudgets, Map.of("year", context.year(), "budgetIds", budgetIds, "subBudgets", subBudgets));
    }

    private record Key(Long categoryId, String normalizedName, Long participantId) {
    }

    private record Payload(int rowNumber, String name, Long categoryId, Long participantId, BigDecimal value, Integer month) {
    }

    private record Context(Integer year, String name) {
    }
}
