package com.easyfinance.imports.application.handler;

import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.port.out.CategoryRepositoryPort;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.port.in.CancelDebtPort;
import com.easyfinance.debts.application.port.in.CreateManualDebtPort;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtCapitalMovement;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.imports.application.ImportContext;
import com.easyfinance.imports.application.port.out.ImportLookupPort;
import com.easyfinance.imports.application.support.ImportChoices;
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
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.imports.domain.model.ImportWarning;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.Money;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Crea deudas con el comando completo existente ({@link CreateManualDebtCommand}): modalidad, interés, planificación de pagos
 * y presupuesto. No fabrica historiales de pagos ni amortizaciones.
 */
@Component
public class DebtImportHandler implements ImportHandler {

    static final String NAME = "name";
    static final String DESCRIPTION = "description";
    static final String CAPITAL = "capital";
    static final String REMAINING = "remaining";
    static final String INSTALLMENTS = "installments";
    static final String INSTALLMENT_AMOUNT = "installmentAmount";
    static final String START = "startDate";
    static final String DUE = "dueDate";
    static final String PARTICIPANT = "participant";
    static final String NOTES = "notes";
    static final String STATUS = "status";
    static final String MODE = "mode";
    static final String RATE = "rate";
    static final String ORIGINATED = "originatedOn";
    static final String INITIAL_DATE = "initialPrincipalDate";
    static final String INITIAL_PRECISION = "initialPrincipalPrecision";
    static final String IN_BUDGET = "includeInBudget";
    static final String BUDGET_CATEGORY = "budgetCategory";

    private static final Map<String, String> MODES = RowReader.choices(
            "STANDARD", "STANDARD", "ESTANDAR", "STANDARD", "CUOTAS", "STANDARD",
            "INTEREST_ONLY", "INTEREST_ONLY", "SOLOINTERESES", "INTEREST_ONLY", "SOLO INTERESES", "INTEREST_ONLY");
    private static final Map<String, String> PRECISIONS = RowReader.choices(
            "EXACT", "EXACT", "EXACTA", "EXACT", "APPROXIMATE", "APPROXIMATE", "APROXIMADA", "APPROXIMATE", "UNKNOWN", "UNKNOWN", "DESCONOCIDA", "UNKNOWN");

    static final List<ColumnSpec> COLUMNS = List.of(
            ColumnSpec.of(NAME, "Nombre", ColumnSpec.Kind.TEXT).required().example("Préstamo vehículo")
                    .description("Nombre de la deuda (máx. 150 caracteres).").build(),
            ColumnSpec.of(DESCRIPTION, "Descripción", ColumnSpec.Kind.TEXT).example("Banco X")
                    .description("Texto libre opcional (máx. 500).").aliases("Descripcion").build(),
            ColumnSpec.of(CAPITAL, "Capital", ColumnSpec.Kind.AMOUNT).required().example("12000000")
                    .description("Capital inicial de la deuda (mayor que 0).").aliases("Capital inicial").build(),
            ColumnSpec.of(REMAINING, "SaldoPendiente", ColumnSpec.Kind.AMOUNT).example("9000000")
                    .description("Saldo pendiente actual si ya se pagó parte (no puede superar el capital). Vacío = igual al capital. No aplica a INTEREST_ONLY.")
                    .aliases("Saldo pendiente", "Saldo").build(),
            ColumnSpec.of(INSTALLMENTS, "NumeroCuotas", ColumnSpec.Kind.INTEGER).example("24")
                    .description("Número de cuotas programadas. Va junto con ValorCuota.").aliases("Número de cuotas", "Numero cuotas", "Cuotas").build(),
            ColumnSpec.of(INSTALLMENT_AMOUNT, "ValorCuota", ColumnSpec.Kind.AMOUNT).example("620000")
                    .description("Valor de cada cuota. Va junto con NumeroCuotas.").aliases("Valor cuota", "Valor de la cuota").build(),
            ColumnSpec.of(START, "FechaInicio", ColumnSpec.Kind.DATE).required().example("2026-01-15")
                    .description("Fecha de inicio operativo de la deuda (en INTEREST_ONLY, desde cuándo se lleva el historial en el sistema).")
                    .aliases("Fecha inicio", "Fecha de inicio").build(),
            ColumnSpec.of(DUE, "FechaVencimiento", ColumnSpec.Kind.DATE).example("2028-01-15")
                    .description("Fecha de vencimiento (opcional).").aliases("Fecha vencimiento", "Fecha de vencimiento").build(),
            ColumnSpec.of(PARTICIPANT, "Participante", ColumnSpec.Kind.TEXT).catalog("Participantes")
                    .description("Participante responsable. Vacío = usted.").build(),
            ColumnSpec.of(NOTES, "Notas", ColumnSpec.Kind.TEXT).description("Notas libres (máx. 1000).").build(),
            ColumnSpec.of(STATUS, "Estado", ColumnSpec.Kind.TEXT).example("ACTIVE").values("ACTIVE", "CANCELLED")
                    .description("ACTIVE (por defecto) o CANCELLED (la deuda se crea y se cancela).").build(),
            ColumnSpec.of(MODE, "Modalidad", ColumnSpec.Kind.TEXT).example("STANDARD").values("STANDARD", "INTEREST_ONLY")
                    .description("STANDARD (por defecto, con o sin cuotas) o INTEREST_ONLY (solo intereses; el capital inicial se registra como movimiento inicial).")
                    .aliases("Modalidad de pago", "Modalidad de deuda").build(),
            ColumnSpec.of(RATE, "TasaInteresMensual", ColumnSpec.Kind.PERCENT).example("1.5%")
                    .description("Solo INTEREST_ONLY (obligatoria): tasa de interés mensual, mayor que 0 y hasta 100 %.")
                    .aliases("Tasa de interés mensual", "Tasa interes mensual", "Tasa de interes", "Tasa").build(),
            ColumnSpec.of(ORIGINATED, "FechaOriginacion", ColumnSpec.Kind.DATE)
                    .description("Fecha original del préstamo (opcional, puede ser desconocida).").aliases("Fecha originación", "Fecha de originación").build(),
            ColumnSpec.of(INITIAL_DATE, "FechaCapitalInicial", ColumnSpec.Kind.DATE)
                    .description("Solo INTEREST_ONLY: fecha del desembolso inicial (opcional).").aliases("Fecha capital inicial", "Fecha del desembolso inicial").build(),
            ColumnSpec.of(INITIAL_PRECISION, "PrecisionFechaCapital", ColumnSpec.Kind.TEXT).values("EXACT", "APPROXIMATE", "UNKNOWN")
                    .description("Solo INTEREST_ONLY: EXACT, APPROXIMATE o UNKNOWN (por defecto).").aliases("Precisión fecha capital", "Precision fecha capital").build(),
            ColumnSpec.of(IN_BUDGET, "IncluirEnPresupuesto", ColumnSpec.Kind.TEXT).values("SI", "NO").example("NO")
                    .description("SI para que las cuotas futuras (o el interés periódico) aparezcan en presupuestos. Requiere CategoriaPresupuesto. Por defecto NO.")
                    .aliases("Incluir en presupuesto").build(),
            ColumnSpec.of(BUDGET_CATEGORY, "CategoriaPresupuesto", ColumnSpec.Kind.TEXT).catalog("Categorías de gasto")
                    .description("Categoría activa donde se planifican los pagos de la deuda en presupuestos.")
                    .aliases("Categoría presupuesto", "Categoría de presupuesto", "Categoria de presupuesto", "CategoríaPresupuesto").build()
    );

    private final ParticipantResolver participantResolver;
    private final CatalogValidationPort catalogValidationPort;
    private final CategoryRepositoryPort categoryRepository;
    private final CreateManualDebtPort createManualDebtPort;
    private final CancelDebtPort cancelDebtPort;
    private final ImportLookupPort lookup;

    public DebtImportHandler(
            ParticipantResolver participantResolver,
            CatalogValidationPort catalogValidationPort,
            CategoryRepositoryPort categoryRepository,
            CreateManualDebtPort createManualDebtPort,
            CancelDebtPort cancelDebtPort,
            ImportLookupPort lookup
    ) {
        this.participantResolver = participantResolver;
        this.catalogValidationPort = catalogValidationPort;
        this.categoryRepository = categoryRepository;
        this.createManualDebtPort = createManualDebtPort;
        this.cancelDebtPort = cancelDebtPort;
        this.lookup = lookup;
    }

    @Override
    public ImportType type() {
        return ImportType.DEBTS;
    }

    @Override
    public TableSpec tableSpec() {
        return new TableSpec(COLUMNS, List.of("Deudas"));
    }

    @Override
    public TemplateSpec template(ImportContext ctx) {
        Map<String, List<String>> catalogs = new LinkedHashMap<>();
        catalogs.put("Participantes", participantResolver.catalog(ctx.accountId()).labels());
        catalogs.put("Categorías de gasto", categoryRepository.findActiveExpenseByAccountId(ctx.accountId()).stream().map(c -> c.name()).toList());
        return new TemplateSpec("easy-finance-plantilla-deudas.xlsx", "Importación de deudas",
                TemplateTexts.instructions("Crea deudas manuales en la cuenta.", List.of(
                        "• Solo se crea la deuda con su saldo actual: no se importan historiales de pagos ni amortizaciones. Los pagos se registran desde la importación de gastos o el módulo de deudas.",
                        "• STANDARD: capital, saldo pendiente opcional y, si quiere cuotas programadas, NumeroCuotas y ValorCuota juntos.",
                        "• INTEREST_ONLY: capital + TasaInteresMensual obligatoria; no lleva SaldoPendiente ni cuotas.",
                        "• IncluirEnPresupuesto = SI requiere CategoriaPresupuesto (genera la planificación en presupuestos con la regla existente de deudas).",
                        "• Una deuda con el mismo nombre, capital y fecha de inicio que una existente se avisa como posible duplicado.")),
                COLUMNS,
                List.of(
                        List.of("Préstamo vehículo", "Banco X", "12000000", "9000000", "24", "620000", "2026-01-15", "2028-01-15", "", "", "ACTIVE", "STANDARD", "", "", "", "", "SI", "Deudas"),
                        List.of("Préstamo familiar", "", "5000000", "", "", "", "2026-02-01", "", "", "", "ACTIVE", "INTEREST_ONLY", "1.5%", "2025-12-01", "2025-12-01", "EXACT", "NO", "")),
                catalogs);
    }

    @Override
    public ImportAnalysis analyze(ImportContext ctx, ImportTable table) {
        ParticipantResolver.Catalog participants = participantResolver.catalog(ctx.accountId());
        Set<String> existing = new HashSet<>();
        for (var k : lookup.nonCancelledDebts(ctx.accountId())) {
            existing.add(key(k.name(), k.amount(), k.startDate()));
        }
        Map<String, Integer> inFile = new HashMap<>();
        List<AnalyzedRow> rows = new ArrayList<>();
        for (ImportTable.Row tableRow : table.rows()) {
            RowReader row = new RowReader(tableRow, COLUMNS);
            String name = row.requiredText(NAME);
            String description = row.text(DESCRIPTION);
            BigDecimal capital = row.amount(CAPITAL, true);
            BigDecimal remaining = row.amount(REMAINING, false);
            Integer installments = row.integer(INSTALLMENTS, false, 1, 1200);
            BigDecimal installmentAmount = row.amount(INSTALLMENT_AMOUNT, false);
            LocalDate start = row.date(START, true);
            LocalDate due = row.date(DUE, false);
            String notes = row.text(NOTES);
            String status = row.isBlank(STATUS) ? "ACTIVE" : row.choice(STATUS, false, ImportChoices.LEDGER_STATUS);
            String modeName = row.isBlank(MODE) ? "STANDARD" : row.choice(MODE, false, MODES);
            BigDecimal rate = row.percent(RATE);
            LocalDate originated = row.date(ORIGINATED, false);
            LocalDate initialDate = row.date(INITIAL_DATE, false);
            String precisionName = row.isBlank(INITIAL_PRECISION) ? null : row.choice(INITIAL_PRECISION, false, PRECISIONS);
            String inBudgetName = row.isBlank(IN_BUDGET) ? "NO" : row.choice(IN_BUDGET, false, ImportChoices.YES_NO);
            String budgetCategoryName = row.text(BUDGET_CATEGORY);
            ParticipantResolver.Resolution participant = participantResolver.resolve(row, PARTICIPANT, ctx.access(), participants, false);

            if (name != null && name.length() > 150) {
                row.error(NAME, "TEXT_TOO_LONG", "supera los 150 caracteres permitidos.");
            }
            if ((installments == null) != (installmentAmount == null) && !row.hasErrors()) {
                row.error(installments == null ? INSTALLMENTS : INSTALLMENT_AMOUNT, "DEBT_INSTALLMENTS_INCOMPLETE", "NumeroCuotas y ValorCuota deben completarse juntos.");
            }
            if (remaining != null && capital != null && remaining.compareTo(capital) > 0) {
                row.error(REMAINING, "DEBT_REMAINING_EXCEEDS_CAPITAL", "el saldo pendiente no puede superar el capital.");
            }
            DebtRepaymentMode mode = modeName == null ? null : DebtRepaymentMode.valueOf(modeName);
            if (mode == DebtRepaymentMode.INTEREST_ONLY) {
                if (remaining != null) {
                    row.error(REMAINING, "DEBT_INTEREST_ONLY_REMAINING_NOT_ALLOWED", "no aplica a INTEREST_ONLY: el saldo es el capital.");
                }
                if (row.isBlank(RATE)) {
                    row.error(RATE, "REQUIRED", "es obligatoria para la modalidad INTEREST_ONLY.");
                }
            } else if (mode == DebtRepaymentMode.STANDARD) {
                for (String key : List.of(RATE, INITIAL_DATE, INITIAL_PRECISION)) {
                    if (!row.isBlank(key)) {
                        row.error(key, "DEBT_FIELD_ONLY_INTEREST_ONLY", "solo aplica a la modalidad INTEREST_ONLY.");
                    }
                }
            }
            Long budgetCategoryId = null;
            if (budgetCategoryName != null) {
                var found = catalogValidationPort.findCategoryForValidation(ctx.accountId(), ImportText.catalogKey(budgetCategoryName));
                if (found.isEmpty() || found.get().status() != CatalogStatus.ACTIVE) {
                    row.error(BUDGET_CATEGORY, "CATEGORY_NOT_FOUND", "la categoría «" + budgetCategoryName + "» no existe en la cuenta o está inactiva.");
                } else {
                    budgetCategoryId = found.get().id();
                }
            }
            boolean includeInBudget = "SI".equals(inBudgetName);
            if (includeInBudget && budgetCategoryName == null) {
                row.error(BUDGET_CATEGORY, "DEBT_CATEGORY_REQUIRED", "es obligatoria cuando IncluirEnPresupuesto es SI.");
            }
            CapitalMovementDatePrecision precision = precisionName == null ? CapitalMovementDatePrecision.UNKNOWN : CapitalMovementDatePrecision.valueOf(precisionName);

            Payload payload = null;
            if (!row.hasErrors()) {
                payload = new Payload(name, description, capital, remaining, installments, installmentAmount, start, due, participant.participantId(),
                        notes, status, mode, rate, originated, initialDate, precision, includeInBudget, budgetCategoryId);
                try {
                    preValidate(ctx, payload);
                } catch (DomainException ex) {
                    row.error(null, ex.code(), "la deuda no cumple las reglas del módulo de deudas: " + ex.getMessage() + " (" + ex.code() + ").");
                    payload = null;
                }
            }
            if (payload != null && "ACTIVE".equals(status)) {
                String key = key(name, capital, start);
                Integer first = inFile.putIfAbsent(key, row.rowNumber());
                if (existing.contains(key)) {
                    row.warning(ImportWarning.POSSIBLE_DUPLICATE, "posible duplicado: ya existe una deuda con el mismo nombre, capital y fecha de inicio.");
                } else if (first != null) {
                    row.warning(ImportWarning.POSSIBLE_DUPLICATE, "posible duplicado de la fila " + first + " de este archivo (mismo nombre, capital y fecha de inicio).");
                }
            }
            rows.add(new AnalyzedRow(row.rowNumber(), row.errors(), row.warnings(), row.values(), payload));
        }
        return new ImportAnalysis(rows, null);
    }

    /** Ejecuta las fábricas del dominio (puras, sin persistencia) para detectar reglas incumplidas ya en la vista previa. */
    private void preValidate(ImportContext ctx, Payload p) {
        Long participantId = p.participantId();
        if (p.mode() == DebtRepaymentMode.INTEREST_ONLY) {
            Debt.createInterestOnly(ctx.accountId(), participantId, p.name(), p.description(), Money.cop(p.capital()), p.start(), p.due(), p.notes(),
                    p.rate(), null, p.originatedOn(), p.installments(), p.installmentAmount() == null ? null : Money.cop(p.installmentAmount()), p.includeInBudget());
            DebtCapitalMovement.initialPrincipal(ctx.accountId(), 1L, Money.cop(p.capital()), p.initialPrincipalDate(), p.precision(), null);
        } else {
            Debt.createManual(ctx.accountId(), participantId, p.name(), p.description(), Money.cop(p.capital()), p.installments(),
                    p.installmentAmount() == null ? null : Money.cop(p.installmentAmount()), p.start(), p.due(), p.notes(),
                    p.remaining() == null ? null : Money.cop(p.remaining()), null, null, p.originatedOn(), p.includeInBudget(), p.budgetCategoryId());
        }
    }

    private static String key(String name, BigDecimal capital, LocalDate start) {
        return ImportText.normalize(name) + "|" + capital.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + "|" + start;
    }

    @Override
    public Execution execute(ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows) {
        List<Long> ids = new ArrayList<>();
        for (AnalyzedRow row : rows) {
            Payload p = (Payload) row.payload();
            ids.add(RowExecution.run(row.rowNumber(), () -> {
                var created = createManualDebtPort.createManualDebt(new CreateManualDebtCommand(
                        ctx.accountId(), p.participantId(), p.name(), p.description(), Money.cop(p.capital()), p.installments(),
                        p.installmentAmount() == null ? null : Money.cop(p.installmentAmount()), p.start(), p.due(), p.notes(),
                        p.remaining() == null ? null : Money.cop(p.remaining()), p.mode(), p.rate(),
                        null, p.originatedOn(), p.initialPrincipalDate(),
                        p.precision(), p.includeInBudget(), p.budgetCategoryId()));
                if ("CANCELLED".equals(p.status())) {
                    cancelDebtPort.cancelDebt(ctx.accountId(), created.id());
                }
                return created.id();
            }));
        }
        return new Execution(ids.size(), Map.of("debtIds", ids));
    }

    private record Payload(String name, String description, BigDecimal capital, BigDecimal remaining, Integer installments,
                           BigDecimal installmentAmount, LocalDate start, LocalDate due, Long participantId, String notes, String status,
                           DebtRepaymentMode mode, BigDecimal rate, LocalDate originatedOn, LocalDate initialPrincipalDate,
                           CapitalMovementDatePrecision precision, boolean includeInBudget, Long budgetCategoryId) {
    }
}
