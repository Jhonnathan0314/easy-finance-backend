package com.easyfinance.imports.application.handler;

import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.port.out.CategoryRepositoryPort;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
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
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.command.FinancialPeriodChoice;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.port.out.IncomeDestinationPort;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.Money;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class IncomeImportHandler implements ImportHandler {

    static final String DATE = "date";
    static final String DESCRIPTION = "description";
    static final String CATEGORY = "category";
    static final String AMOUNT = "amount";
    static final String PARTICIPANT = "participant";
    static final String FINANCIAL_ACCOUNT = "financialAccount";
    static final String STATUS = "status";
    static final String PERIOD_YEAR = "periodYear";
    static final String PERIOD_MONTH = "periodMonth";

    static final List<ColumnSpec> COLUMNS = List.of(
            ColumnSpec.of(DATE, "Fecha", ColumnSpec.Kind.DATE).required().example("2026-03-05")
                    .description("Fecha de recepción del ingreso (aaaa-mm-dd).").aliases("Fecha (yyyy-MM-dd)", "Fecha de recepción", "Fecha recepcion").build(),
            ColumnSpec.of(DESCRIPTION, "Descripción", ColumnSpec.Kind.TEXT).required().example("Salario marzo")
                    .description("Descripción libre del ingreso (máx. 500 caracteres).").aliases("Descripcion").build(),
            ColumnSpec.of(CATEGORY, "Categoría", ColumnSpec.Kind.TEXT).required().example("Salario").catalog("Categorías de ingreso")
                    .description("Categoría de tipo INGRESO, activa, de la hoja «Valores».").aliases("Categoria", "Categoraa").build(),
            ColumnSpec.of(AMOUNT, "Monto", ColumnSpec.Kind.AMOUNT).required().example("3500000")
                    .description("Importe mayor que 0.").aliases("Valor").build(),
            ColumnSpec.of(PARTICIPANT, "Participante", ColumnSpec.Kind.TEXT).catalog("Participantes")
                    .description("Participante al que se asigna. Vacío = usted.").build(),
            ColumnSpec.of(FINANCIAL_ACCOUNT, "Cuenta financiera", ColumnSpec.Kind.TEXT).catalog("Cuentas financieras")
                    .description("Cuenta financiera destino (efectivo, banco o billetera activa). Vacío = sin destino. Un miembro solo puede usar cuentas propias.")
                    .aliases("CuentaFinanciera", "Cuenta financiera destino", "Cuenta destino").build(),
            ColumnSpec.of(STATUS, "Estado", ColumnSpec.Kind.TEXT).example("ACTIVE").values("ACTIVE", "CANCELLED")
                    .description("ACTIVE (por defecto si queda vacío) o CANCELLED (el ingreso se crea y queda anulado).").build(),
            ColumnSpec.of(PERIOD_YEAR, "Año periodo", ColumnSpec.Kind.INTEGER)
                    .description("Año del período financiero asignado. Déjelo vacío junto con el mes para período automático.")
                    .aliases("Anio periodo", "Año período", "Anio período", "Año del periodo").build(),
            ColumnSpec.of(PERIOD_MONTH, "Mes periodo", ColumnSpec.Kind.INTEGER)
                    .description("Mes (1-12) del período financiero asignado. Año y mes van juntos o ambos vacíos.")
                    .aliases("Mes período", "Mes del periodo").build()
    );

    private final CatalogValidationPort catalogValidationPort;
    private final CategoryRepositoryPort categoryRepository;
    private final ParticipantResolver participantResolver;
    private final CreateIncomePort createIncomePort;
    private final CancelIncomePort cancelIncomePort;
    private final IncomeDestinationPort destinationPort;
    private final ImportLookupPort lookup;

    public IncomeImportHandler(
            CatalogValidationPort catalogValidationPort,
            CategoryRepositoryPort categoryRepository,
            ParticipantResolver participantResolver,
            CreateIncomePort createIncomePort,
            CancelIncomePort cancelIncomePort,
            IncomeDestinationPort destinationPort,
            ImportLookupPort lookup
    ) {
        this.catalogValidationPort = catalogValidationPort;
        this.categoryRepository = categoryRepository;
        this.participantResolver = participantResolver;
        this.createIncomePort = createIncomePort;
        this.cancelIncomePort = cancelIncomePort;
        this.destinationPort = destinationPort;
        this.lookup = lookup;
    }

    @Override
    public ImportType type() {
        return ImportType.INCOMES;
    }

    @Override
    public TableSpec tableSpec() {
        return new TableSpec(COLUMNS, List.of("Ingresos"));
    }

    @Override
    public TemplateSpec template(ImportContext ctx) {
        Map<String, List<String>> catalogs = new java.util.LinkedHashMap<>();
        catalogs.put("Categorías de ingreso", categoryRepository.findActiveIncomeByAccountId(ctx.accountId()).stream().map(c -> c.name()).toList());
        catalogs.put("Participantes", participantResolver.catalog(ctx.accountId()).labels());
        catalogs.put("Cuentas financieras", lookup.activeLiquidFinancialAccounts(ctx.accountId()).stream().map(ImportLookupPort.FinancialAccountView::name).toList());
        return new TemplateSpec("easy-finance-plantilla-ingresos.xlsx", "Importación de ingresos",
                TemplateTexts.instructions("Registra ingresos en la cuenta.", List.of(
                        "• Período financiero: deje «Año periodo» y «Mes periodo» vacíos para que siga la fecha, o complete ambos para asignarlo explícitamente.",
                        "• Cuenta financiera: opcional; debe estar activa, ser líquida y el ingreso debe ser posterior a su saldo inicial.",
                        "• Estado CANCELLED crea el ingreso ya anulado (no suma). Nunca se activa un ingreso anulado.",
                        "• Un ingreso con la misma fecha, monto, descripción y categoría que uno existente se avisa como posible duplicado.")),
                COLUMNS,
                List.of(List.of("2026-03-05", "Salario marzo", "Salario", "3500000", "", "Cuenta de ahorros", "ACTIVE", "", "")),
                catalogs);
    }

    @Override
    public ImportAnalysis analyze(ImportContext ctx, ImportTable table) {
        ParticipantResolver.Catalog participants = participantResolver.catalog(ctx.accountId());
        Map<String, ImportLookupPort.FinancialAccountView> financialAccounts = lookup.activeLiquidFinancialAccounts(ctx.accountId()).stream()
                .collect(Collectors.toMap(f -> ImportText.catalogKey(f.name()), f -> f, (a, b) -> a));
        List<RowReader> readers = new ArrayList<>();
        List<Payload> payloads = new ArrayList<>();
        for (ImportTable.Row tableRow : table.rows()) {
            RowReader row = new RowReader(tableRow, COLUMNS);
            LocalDate date = row.date(DATE, true);
            String description = row.requiredText(DESCRIPTION);
            if (description != null && description.length() > 500) {
                row.error(DESCRIPTION, "TEXT_TOO_LONG", "supera los 500 caracteres permitidos.");
            }
            String categoryName = row.requiredText(CATEGORY);
            BigDecimal amount = row.amount(AMOUNT, true);
            String status = row.isBlank(STATUS) ? "ACTIVE" : row.choice(STATUS, false, ImportChoices.LEDGER_STATUS);
            Long categoryId = category(row, ctx, categoryName);
            ParticipantResolver.Resolution participant = participantResolver.resolve(row, PARTICIPANT, ctx.access(), participants, false);
            YearMonth period = period(row);
            Long financialAccountId = financialAccount(row, ctx, financialAccounts, date);
            boolean ok = !row.hasErrors();
            readers.add(row);
            payloads.add(ok ? new Payload(date, description, categoryId, amount, participant.participantId(), financialAccountId, status, period) : null);
        }
        detectDuplicates(ctx, readers, payloads);
        List<AnalyzedRow> rows = new ArrayList<>();
        for (int i = 0; i < readers.size(); i++) {
            RowReader r = readers.get(i);
            rows.add(new AnalyzedRow(r.rowNumber(), r.errors(), r.warnings(), r.values(), payloads.get(i)));
        }
        return new ImportAnalysis(rows, null);
    }

    private Long category(RowReader row, ImportContext ctx, String categoryName) {
        if (categoryName == null) {
            return null;
        }
        var found = catalogValidationPort.findCategoryForValidation(ctx.accountId(), ImportText.catalogKey(categoryName));
        if (found.isEmpty() || found.get().status() != CatalogStatus.ACTIVE) {
            row.error(CATEGORY, "CATEGORY_NOT_FOUND", "la categoría «" + categoryName + "» no existe en la cuenta o está inactiva.");
            return null;
        }
        if (found.get().type() != CategoryType.INCOME) {
            row.error(CATEGORY, "CATEGORY_INVALID_TYPE", "la categoría «" + categoryName + "» no es de tipo INGRESO.");
            return null;
        }
        return found.get().id();
    }

    /** CICLOS-01 F1: ambas vacías = período automático; ambas válidas = asignación explícita; cualquier otra cosa es error de fila. */
    private YearMonth period(RowReader row) {
        boolean noYear = row.isBlank(PERIOD_YEAR);
        boolean noMonth = row.isBlank(PERIOD_MONTH);
        if (noYear && noMonth) {
            return null;
        }
        Integer year = noYear ? null : row.integer(PERIOD_YEAR, false, 2000, 2100);
        Integer month = noMonth ? null : row.integer(PERIOD_MONTH, false, 1, 12);
        if (noYear || noMonth) {
            row.error(noYear ? PERIOD_YEAR : PERIOD_MONTH, "INCOME_PERIOD_INCOMPLETE", "el período está incompleto: indique año y mes o deje ambos vacíos.");
            return null;
        }
        return year == null || month == null ? null : YearMonth.of(year, month);
    }

    private Long financialAccount(RowReader row, ImportContext ctx, Map<String, ImportLookupPort.FinancialAccountView> accounts, LocalDate date) {
        String name = row.text(FINANCIAL_ACCOUNT);
        if (name == null) {
            return null;
        }
        var account = accounts.get(ImportText.catalogKey(name));
        if (account == null) {
            row.error(FINANCIAL_ACCOUNT, "FINANCIAL_ACCOUNT_NOT_FOUND", "la cuenta financiera «" + name + "» no existe, está inactiva o no es líquida (efectivo, banco o billetera).");
            return null;
        }
        if (date != null) {
            try {
                destinationPort.validate(ctx.accountId(), account.id(), date, ownerOrNull(ctx));
            } catch (DomainException ex) {
                row.error(FINANCIAL_ACCOUNT, ex.code(), destinationMessage(ex));
                return null;
            }
        }
        row.display(FINANCIAL_ACCOUNT, account.name());
        return account.id();
    }

    private static Long ownerOrNull(ImportContext ctx) {
        return ctx.access().membership().role() == com.easyfinance.accounts.domain.model.AccountParticipantRole.ACCOUNT_ADMIN
                ? null : ctx.access().membership().participantId();
    }

    private static String destinationMessage(DomainException ex) {
        return switch (ex.code()) {
            case "INCOME_DESTINATION_NOT_FOUND" -> "la cuenta financiera destino no existe.";
            case "INCOME_DESTINATION_NOT_ALLOWED" -> "un miembro solo puede recibir ingresos en cuentas financieras propias.";
            case "INCOME_DESTINATION_NOT_LIQUID" -> "el ingreso solo puede recibirse en una cuenta de efectivo, banco o billetera.";
            case "INCOME_DESTINATION_INACTIVE" -> "la cuenta financiera destino está inactiva.";
            case "INCOME_DESTINATION_BEFORE_OPENING" -> "la fecha del ingreso debe ser posterior al saldo inicial de la cuenta destino.";
            default -> "la cuenta financiera destino no es válida.";
        };
    }

    private void detectDuplicates(ImportContext ctx, List<RowReader> readers, List<Payload> payloads) {
        List<Payload> active = payloads.stream().filter(p -> p != null && "ACTIVE".equals(p.status())).toList();
        if (active.isEmpty()) {
            return;
        }
        LocalDate from = active.stream().map(Payload::date).min(LocalDate::compareTo).orElseThrow();
        LocalDate to = active.stream().map(Payload::date).max(LocalDate::compareTo).orElseThrow();
        Set<String> existing = new HashSet<>();
        for (var k : lookup.activeIncomes(ctx.accountId(), from, to)) {
            existing.add(key(k.date(), k.amount(), k.description(), k.categoryId()));
        }
        Map<String, Integer> inFile = new HashMap<>();
        for (int i = 0; i < readers.size(); i++) {
            Payload p = payloads.get(i);
            if (p == null || !"ACTIVE".equals(p.status())) {
                continue;
            }
            String key = key(p.date(), p.amount(), p.description(), p.categoryId());
            Integer first = inFile.putIfAbsent(key, readers.get(i).rowNumber());
            if (existing.contains(key)) {
                readers.get(i).warning(ImportWarning.POSSIBLE_DUPLICATE, "posible duplicado: ya existe un ingreso activo con la misma fecha, monto, descripción y categoría.");
            } else if (first != null) {
                readers.get(i).warning(ImportWarning.POSSIBLE_DUPLICATE, "posible duplicado de la fila " + first + " de este archivo (misma fecha, monto, descripción y categoría).");
            }
        }
    }

    private static String key(LocalDate date, BigDecimal amount, String description, Long categoryId) {
        return date + "|" + amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + "|" + ImportText.normalize(description) + "|" + categoryId;
    }

    @Override
    public Execution execute(ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows) {
        List<Long> ids = new ArrayList<>();
        for (AnalyzedRow row : rows) {
            Payload p = (Payload) row.payload();
            ids.add(RowExecution.run(row.rowNumber(), () -> {
                var created = createIncomePort.createIncome(new CreateIncomeCommand(
                        ctx.accountId(), p.participantId(), p.categoryId(), p.description(), Money.cop(p.amount()), p.date(), p.financialAccountId(),
                        p.period() == null ? null : FinancialPeriodChoice.explicit(p.period().getYear(), p.period().getMonthValue())));
                if ("CANCELLED".equals(p.status())) {
                    cancelIncomePort.cancelIncome(ctx.accountId(), created.id());
                }
                return created.id();
            }));
        }
        return new Execution(ids.size(), Map.of("incomeIds", ids));
    }

    private record Payload(LocalDate date, String description, Long categoryId, BigDecimal amount, Long participantId,
                           Long financialAccountId, String status, YearMonth period) {
    }
}
