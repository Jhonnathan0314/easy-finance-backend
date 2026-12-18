package com.easyfinance.imports.application.handler;

import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.port.out.CategoryRepositoryPort;
import com.easyfinance.catalogs.application.port.out.PaymentMethodRepositoryPort;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.RegisterDebtPaymentPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.expenses.application.command.CreateImportedExpenseCommand;
import com.easyfinance.expenses.application.port.in.CancelExpensePort;
import com.easyfinance.expenses.application.port.in.CreateImportedExpensePort;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Importa gastos. Un pago de deuda se registra UNA sola vez por el camino existente (pago de deuda + gasto vinculado a ese pago), como siempre.
 * La columna «Estado» se respeta: el dominio no permite crear un gasto ya anulado, así que se crea con el caso de uso existente y se anula con
 * {@code CancelExpensePort} (auditado); un gasto anulado nunca queda activo.
 */
@Component
public class ExpenseImportHandler implements ImportHandler {

    static final String DATE = "date";
    static final String DESCRIPTION = "description";
    static final String AMOUNT = "amount";
    static final String CATEGORY = "category";
    static final String PAYMENT_METHOD = "paymentMethod";
    static final String PAYMENT_STATE = "paymentState";
    static final String APPLIES_DEBT = "appliesDebtPayment";
    static final String DEBT = "debt";
    static final String DEBT_TYPE = "debtPaymentType";
    static final String DEBT_NOTES = "debtPaymentNotes";
    static final String PARTICIPANT = "participant";
    static final String STATUS = "status";

    private static final String DEFAULT_DEBT_PAYMENT_NOTES = "Pago registrado desde importacion de gastos";
    private static final Pattern DEBT_ID_SUFFIX = Pattern.compile("\\(#(\\d+)\\)\\s*$");

    private static final Map<String, String> PAYMENT_STATES = RowReader.choices(
            "PENDING", "PENDING", "PENDIENTE", "PENDING", "PARTIAL", "PARTIAL", "PARCIAL", "PARTIAL",
            "IN_POCKET", "IN_POCKET", "EN BOLSILLO", "IN_POCKET", "ENBOLSILLO", "IN_POCKET", "PAID", "PAID", "PAGADO", "PAID");
    private static final Map<String, String> DEBT_TYPES = RowReader.choices(
            "INSTALLMENT", "INSTALLMENT", "CUOTA", "INSTALLMENT", "CAPITAL_PAYMENT", "CAPITAL_PAYMENT", "ABONO A CAPITAL", "CAPITAL_PAYMENT", "ABONO CAPITAL", "CAPITAL_PAYMENT");

    static final List<ColumnSpec> COLUMNS = List.of(
            ColumnSpec.of(DATE, "Fecha", ColumnSpec.Kind.DATE).required().example("2026-03-12").description("Fecha del gasto (aaaa-mm-dd).").build(),
            ColumnSpec.of(DESCRIPTION, "Descripción", ColumnSpec.Kind.TEXT).required().example("Mercado semanal")
                    .description("Descripción libre del gasto (máx. 500 caracteres).").aliases("Descripcion").build(),
            ColumnSpec.of(AMOUNT, "Monto", ColumnSpec.Kind.AMOUNT).required().example("185000.50").description("Importe mayor que 0.").aliases("Valor").build(),
            ColumnSpec.of(CATEGORY, "Categoría", ColumnSpec.Kind.TEXT).required().example("Alimentación").catalog("Categorías de gasto")
                    .description("Categoría de tipo GASTO activa de la hoja «Valores».").aliases("Categoria", "Categoraa").build(),
            ColumnSpec.of(PAYMENT_METHOD, "MedioPago", ColumnSpec.Kind.TEXT).required().example("Efectivo").catalog("Medios de pago")
                    .description("Medio de pago activo de la hoja «Valores».").aliases("Medio de pago", "Medio pago").build(),
            ColumnSpec.of(PAYMENT_STATE, "EstadoPago", ColumnSpec.Kind.TEXT).required().example("PAID").values("PENDING", "PARTIAL", "IN_POCKET", "PAID")
                    .description("PENDING, PARTIAL, IN_POCKET o PAID. En un pago de deuda se ignora (el gasto queda pagado).").aliases("Estado de pago", "Estado pago").build(),
            ColumnSpec.of(APPLIES_DEBT, "AplicaPagoDeuda", ColumnSpec.Kind.TEXT).example("NO").values("SI", "NO")
                    .description("SI si el gasto es el pago de una deuda (se registra el pago y su gasto una sola vez). Por defecto NO.")
                    .aliases("Aplica pago de deuda", "Aplica pago deuda").build(),
            ColumnSpec.of(DEBT, "Deuda", ColumnSpec.Kind.TEXT).catalog("Deudas activas")
                    .description("Solo si AplicaPagoDeuda = SI: deuda activa de la hoja «Valores».").build(),
            ColumnSpec.of(DEBT_TYPE, "TipoPagoDeuda", ColumnSpec.Kind.TEXT).values("INSTALLMENT", "CAPITAL_PAYMENT")
                    .description("Solo si AplicaPagoDeuda = SI: INSTALLMENT (cuota) o CAPITAL_PAYMENT (abono a capital).")
                    .aliases("Tipo de pago de deuda", "Tipo pago deuda").build(),
            ColumnSpec.of(DEBT_NOTES, "NotasPagoDeuda", ColumnSpec.Kind.TEXT).description("Solo si AplicaPagoDeuda = SI: notas del pago (opcional).")
                    .aliases("Notas pago deuda", "Notas del pago de deuda").build(),
            ColumnSpec.of(PARTICIPANT, "Participante", ColumnSpec.Kind.TEXT).catalog("Participantes")
                    .description("Participante al que se asigna. Vacío = usted.").build(),
            ColumnSpec.of(STATUS, "Estado", ColumnSpec.Kind.TEXT).example("ACTIVE").values("ACTIVE", "CANCELLED")
                    .description("ACTIVE (por defecto si queda vacío) o CANCELLED (el gasto se crea anulado y no suma). Un pago de deuda no puede importarse anulado.").build()
    );

    private final CatalogValidationPort catalogValidationPort;
    private final CategoryRepositoryPort categoryRepository;
    private final PaymentMethodRepositoryPort paymentMethodRepository;
    private final DebtRepositoryPort debtRepository;
    private final ParticipantResolver participantResolver;
    private final CreateImportedExpensePort createImportedExpensePort;
    private final RegisterDebtPaymentPort registerDebtPaymentPort;
    private final CancelExpensePort cancelExpensePort;
    private final ImportLookupPort lookup;

    public ExpenseImportHandler(
            CatalogValidationPort catalogValidationPort,
            CategoryRepositoryPort categoryRepository,
            PaymentMethodRepositoryPort paymentMethodRepository,
            DebtRepositoryPort debtRepository,
            ParticipantResolver participantResolver,
            CreateImportedExpensePort createImportedExpensePort,
            RegisterDebtPaymentPort registerDebtPaymentPort,
            CancelExpensePort cancelExpensePort,
            ImportLookupPort lookup
    ) {
        this.catalogValidationPort = catalogValidationPort;
        this.categoryRepository = categoryRepository;
        this.paymentMethodRepository = paymentMethodRepository;
        this.debtRepository = debtRepository;
        this.participantResolver = participantResolver;
        this.createImportedExpensePort = createImportedExpensePort;
        this.registerDebtPaymentPort = registerDebtPaymentPort;
        this.cancelExpensePort = cancelExpensePort;
        this.lookup = lookup;
    }

    @Override
    public ImportType type() {
        return ImportType.EXPENSES;
    }

    @Override
    public TableSpec tableSpec() {
        return new TableSpec(COLUMNS, List.of("Gastos"));
    }

    @Override
    public TemplateSpec template(ImportContext ctx) {
        Map<String, List<String>> catalogs = new LinkedHashMap<>();
        catalogs.put("Categorías de gasto", categoryRepository.findActiveExpenseByAccountId(ctx.accountId()).stream().map(c -> c.name()).toList());
        catalogs.put("Medios de pago", paymentMethodRepository.findActiveByAccountId(ctx.accountId()).stream().map(m -> m.name()).toList());
        catalogs.put("Participantes", participantResolver.catalog(ctx.accountId()).labels());
        catalogs.put("Deudas activas", debtRepository.findActiveByAccountId(ctx.accountId()).stream().map(ExpenseImportHandler::debtLabel).toList());
        return new TemplateSpec("easy-finance-plantilla-gastos.xlsx", "Importación de gastos",
                TemplateTexts.instructions("Registra gastos en la cuenta.", List.of(
                        "• Estado CANCELLED crea el gasto ya anulado (no suma). Un gasto anulado nunca se importa como activo.",
                        "• Pago de deuda: AplicaPagoDeuda = SI + Deuda + TipoPagoDeuda. El pago se registra una sola vez y su gasto queda vinculado; no cree además un gasto aparte.",
                        "• Un pago no puede superar el saldo pendiente de la deuda (se suman los pagos del mismo archivo).",
                        "• Un gasto con la misma fecha, monto, descripción, categoría y medio de pago que uno existente se avisa como posible duplicado.")),
                COLUMNS,
                List.of(List.of("2026-03-12", "Mercado semanal", "185000.50", "Alimentación", "Efectivo", "PAID", "NO", "", "", "", "", "ACTIVE"),
                        List.of("2026-03-15", "Cuota préstamo", "620000", "Deudas", "Transferencia", "PAID", "SI", "Préstamo vehículo (#12)", "INSTALLMENT", "Cuota 3", "", "ACTIVE")),
                catalogs);
    }

    static String debtLabel(Debt debt) {
        return debt.name() + " (#" + debt.id() + ")";
    }

    @Override
    public ImportAnalysis analyze(ImportContext ctx, ImportTable table) {
        ParticipantResolver.Catalog participants = participantResolver.catalog(ctx.accountId());
        List<Debt> activeDebts = debtRepository.findActiveByAccountId(ctx.accountId());
        Map<Long, BigDecimal> remainingByDebt = new HashMap<>();
        List<RowReader> readers = new ArrayList<>();
        List<Payload> payloads = new ArrayList<>();
        for (ImportTable.Row tableRow : table.rows()) {
            RowReader row = new RowReader(tableRow, COLUMNS);
            LocalDate date = row.date(DATE, true);
            String description = row.requiredText(DESCRIPTION);
            if (description != null && description.length() > 500) {
                row.error(DESCRIPTION, "TEXT_TOO_LONG", "supera los 500 caracteres permitidos.");
            }
            BigDecimal amount = row.amount(AMOUNT, true);
            String categoryName = row.requiredText(CATEGORY);
            String paymentMethodName = row.requiredText(PAYMENT_METHOD);
            String paymentStateName = row.choice(PAYMENT_STATE, true, PAYMENT_STATES);
            String status = row.isBlank(STATUS) ? "ACTIVE" : row.choice(STATUS, false, ImportChoices.LEDGER_STATUS);
            String applies = row.isBlank(APPLIES_DEBT) ? "NO" : row.choice(APPLIES_DEBT, false, ImportChoices.YES_NO);
            String debtText = row.text(DEBT);
            String debtTypeName = row.isBlank(DEBT_TYPE) ? null : row.choice(DEBT_TYPE, false, DEBT_TYPES);
            String debtNotes = row.text(DEBT_NOTES);

            Long categoryId = null;
            if (categoryName != null) {
                var category = catalogValidationPort.findCategoryForValidation(ctx.accountId(), ImportText.catalogKey(categoryName));
                if (category.isEmpty()) {
                    row.error(CATEGORY, "CATEGORY_NOT_FOUND", "la categoría «" + categoryName + "» no existe en la cuenta.");
                } else if (category.get().status() != CatalogStatus.ACTIVE) {
                    row.error(CATEGORY, "CATEGORY_INACTIVE", "la categoría «" + categoryName + "» está inactiva.");
                } else if (category.get().type() != CategoryType.EXPENSE) {
                    row.error(CATEGORY, "CATEGORY_INVALID_TYPE", "la categoría «" + categoryName + "» no es de tipo GASTO.");
                } else {
                    categoryId = category.get().id();
                }
            }
            Long paymentMethodId = null;
            if (paymentMethodName != null) {
                var method = catalogValidationPort.findPaymentMethodForValidation(ctx.accountId(), ImportText.catalogKey(paymentMethodName));
                if (method.isEmpty()) {
                    row.error(PAYMENT_METHOD, "PAYMENT_METHOD_NOT_FOUND", "el medio de pago «" + paymentMethodName + "» no existe en la cuenta.");
                } else if (method.get().status() != CatalogStatus.ACTIVE) {
                    row.error(PAYMENT_METHOD, "PAYMENT_METHOD_INACTIVE", "el medio de pago «" + paymentMethodName + "» está inactivo.");
                } else {
                    paymentMethodId = method.get().id();
                }
            }
            ParticipantResolver.Resolution participant = participantResolver.resolve(row, PARTICIPANT, ctx.access(), participants, false);

            boolean appliesDebt = "SI".equals(applies);
            Long debtId = null;
            DebtPaymentType debtType = null;
            if (appliesDebt) {
                if (debtText == null) {
                    row.error(DEBT, "IMPORT_DEBT_PAYMENT_DEBT_REQUIRED", "es obligatoria cuando AplicaPagoDeuda es SI.");
                }
                if (debtTypeName == null && row.isBlank(DEBT_TYPE)) {
                    row.error(DEBT_TYPE, "IMPORT_DEBT_PAYMENT_TYPE_REQUIRED", "es obligatorio cuando AplicaPagoDeuda es SI (INSTALLMENT o CAPITAL_PAYMENT).");
                }
                debtType = debtTypeName == null ? null : DebtPaymentType.valueOf(debtTypeName);
                if ("CANCELLED".equals(status)) {
                    row.error(STATUS, "IMPORT_DEBT_PAYMENT_CANCELLED_NOT_ALLOWED", "un pago de deuda no puede importarse anulado; anule el pago desde la deuda.");
                }
                if (debtText != null) {
                    Debt debt = resolveDebt(activeDebts, debtText);
                    if (debt == null) {
                        row.error(DEBT, "IMPORT_DEBT_NOT_FOUND", "la deuda «" + debtText + "» no existe o no está activa; elíjala de la lista «Deudas activas».");
                    } else if (debt.state() != DebtState.ACTIVE) {
                        row.error(DEBT, "IMPORT_DEBT_NOT_ACTIVE", "la deuda «" + debt.name() + "» no está activa.");
                    } else if (debt.isInterestOnly() && debtType != DebtPaymentType.CAPITAL_PAYMENT) {
                        // Contrato de Deudas: en solo intereses una cuota separa capital e interés. La hoja tiene un único «Monto», no se puede
                        // repartir sin inventar datos; sólo el abono a capital (todo el monto es capital) es inequívoco.
                        row.error(debtTypeName == null ? DEBT : DEBT_TYPE, "IMPORT_DEBT_INTEREST_ONLY_INSTALLMENT_NOT_SUPPORTED",
                                "la deuda «" + debt.name() + "» es de solo intereses: una cuota separa capital e interés y no puede importarse con un único monto. "
                                        + "Use TipoPagoDeuda = CAPITAL_PAYMENT para un abono a capital o registre la cuota desde la deuda.");
                    } else {
                        debtId = debt.id();
                        row.display(DEBT, debtLabel(debt));
                        if (amount != null) {
                            BigDecimal remaining = remainingByDebt.computeIfAbsent(debtId, id -> debt.remainingBalance().amount());
                            if (amount.compareTo(remaining) > 0) {
                                row.error(AMOUNT, "IMPORT_DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE",
                                        "el pago (" + amount.stripTrailingZeros().toPlainString() + ") supera el saldo pendiente de la deuda («" + debt.name() + "»: " + remaining.stripTrailingZeros().toPlainString() + ", descontando pagos anteriores de este archivo).");
                            } else if (!row.hasErrors()) {
                                remainingByDebt.put(debtId, remaining.subtract(amount));
                            }
                        }
                    }
                }
            } else if (debtText != null || debtTypeName != null || debtNotes != null) {
                row.error(APPLIES_DEBT, "IMPORT_DEBT_PAYMENT_FIELDS_NOT_ALLOWED", "Deuda, TipoPagoDeuda y NotasPagoDeuda deben estar vacías cuando AplicaPagoDeuda es NO.");
            }
            boolean ok = !row.hasErrors();
            readers.add(row);
            payloads.add(ok ? new Payload(date, description, amount, categoryId, paymentMethodId, ExpensePaymentState.valueOf(paymentStateName),
                    participant.participantId(), status, appliesDebt, debtId, debtType, debtNotes) : null);
        }
        detectDuplicates(ctx, readers, payloads);
        List<AnalyzedRow> rows = new ArrayList<>();
        for (int i = 0; i < readers.size(); i++) {
            RowReader r = readers.get(i);
            rows.add(new AnalyzedRow(r.rowNumber(), r.errors(), r.warnings(), r.values(), payloads.get(i)));
        }
        return new ImportAnalysis(rows, null);
    }

    /** Resuelve la deuda por el sufijo «(#id)» y, por compatibilidad con plantillas anteriores, por el nombre (y fecha de inicio si viene) cuando es único. */
    private static Debt resolveDebt(List<Debt> activeDebts, String text) {
        Matcher matcher = DEBT_ID_SUFFIX.matcher(text);
        if (matcher.find()) {
            long id = Long.parseLong(matcher.group(1));
            return activeDebts.stream().filter(d -> d.id() == id).findFirst().orElse(null);
        }
        String namePart = text.contains(" | ") ? text.substring(0, text.indexOf(" | ")) : text;
        String normalized = ImportText.normalize(namePart);
        LocalDate legacyStart = null;
        Matcher start = Pattern.compile("Inicio:\\s*(\\d{4}-\\d{2}-\\d{2})").matcher(text);
        if (start.find()) {
            legacyStart = LocalDate.parse(start.group(1));
        }
        final LocalDate expectedStart = legacyStart;
        List<Debt> matches = activeDebts.stream()
                .filter(d -> ImportText.normalize(d.name()).equals(normalized))
                .filter(d -> expectedStart == null || expectedStart.equals(d.startDate()))
                .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private void detectDuplicates(ImportContext ctx, List<RowReader> readers, List<Payload> payloads) {
        List<Payload> active = payloads.stream().filter(p -> p != null && "ACTIVE".equals(p.status())).toList();
        if (active.isEmpty()) {
            return;
        }
        LocalDate from = active.stream().map(Payload::date).min(LocalDate::compareTo).orElseThrow();
        LocalDate to = active.stream().map(Payload::date).max(LocalDate::compareTo).orElseThrow();
        Set<String> existing = lookup.activeExpenses(ctx.accountId(), from, to).stream()
                .map(k -> key(k.date(), k.amount(), k.description(), k.categoryId(), k.paymentMethodId()))
                .collect(Collectors.toSet());
        Map<String, Integer> inFile = new HashMap<>();
        for (int i = 0; i < readers.size(); i++) {
            Payload p = payloads.get(i);
            if (p == null || !"ACTIVE".equals(p.status())) {
                continue;
            }
            String key = key(p.date(), p.amount(), p.description(), p.categoryId(), p.paymentMethodId());
            Integer first = inFile.putIfAbsent(key, readers.get(i).rowNumber());
            if (existing.contains(key)) {
                readers.get(i).warning(ImportWarning.POSSIBLE_DUPLICATE, "posible duplicado: ya existe un gasto activo con la misma fecha, monto, descripción, categoría y medio de pago.");
            } else if (first != null) {
                readers.get(i).warning(ImportWarning.POSSIBLE_DUPLICATE, "posible duplicado de la fila " + first + " de este archivo (misma fecha, monto, descripción, categoría y medio de pago).");
            }
        }
    }

    private static String key(LocalDate date, BigDecimal amount, String description, Long categoryId, Long paymentMethodId) {
        return date + "|" + amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + "|" + ImportText.normalize(description) + "|" + categoryId + "|" + paymentMethodId;
    }

    @Override
    public Execution execute(ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows) {
        List<Long> expenseIds = new ArrayList<>();
        List<Long> debtPaymentIds = new ArrayList<>();
        for (AnalyzedRow row : rows) {
            Payload p = (Payload) row.payload();
            RowExecution.run(row.rowNumber(), () -> {
                Money amount = Money.cop(p.amount());
                if (p.appliesDebtPayment()) {
                    // Misma ruta que el registro manual (POST .../debts/{id}/payments con createExpense=true): el caso de uso de Deudas crea el gasto
                    // vinculado con el total del pago y aplica las mismas validaciones (propiedad de la cuenta financiera, categoría, medio de pago).
                    var debtPayment = registerDebtPaymentPort.registerDebtPayment(new RegisterDebtPaymentCommand(
                            ctx.accountId(), p.participantId(), p.debtId(), p.debtPaymentType(), amount, Money.zeroCop(), p.date(),
                            p.debtPaymentNotes() == null ? DEFAULT_DEBT_PAYMENT_NOTES : p.debtPaymentNotes(), true, p.categoryId(), p.paymentMethodId(),
                            p.description()));
                    expenseIds.add(debtPayment.createdExpenseId());
                    debtPaymentIds.add(debtPayment.payment().id());
                } else {
                    var expense = createImportedExpensePort.createImportedExpense(new CreateImportedExpenseCommand(
                            ctx.accountId(), p.categoryId(), p.paymentMethodId(), p.participantId(), p.description(), amount, p.date(), p.paymentState()));
                    if ("CANCELLED".equals(p.status())) {
                        cancelExpensePort.cancelExpense(ctx.accountId(), expense.id());
                    }
                    expenseIds.add(expense.id());
                }
            });
        }
        return new Execution(expenseIds.size(), Map.of("expenseIds", expenseIds, "debtPaymentIds", debtPaymentIds));
    }

    private record Payload(LocalDate date, String description, BigDecimal amount, Long categoryId, Long paymentMethodId,
                           ExpensePaymentState paymentState, Long participantId, String status, boolean appliesDebtPayment,
                           Long debtId, DebtPaymentType debtPaymentType, String debtPaymentNotes) {
    }
}
