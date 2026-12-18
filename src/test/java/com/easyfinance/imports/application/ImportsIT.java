package com.easyfinance.imports.application;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.imports.application.port.in.ImportBatchPort;
import com.easyfinance.imports.application.response.ImportBatchView;
import com.easyfinance.imports.application.response.TemplateFile;
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.imports.infrastructure.persistence.ImportBatchCleanupJob;
import com.easyfinance.imports.support.TestWorkbooks;
import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.RegisterDebtPaymentPort;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = {EasyFinanceApplication.class, ImportsIT.TestConfig.class})
@ActiveProfiles("test")
@Testcontainers
class ImportsIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    static final List<String> EXPENSE_HEADERS = List.of("Fecha", "Descripción", "Monto", "Categoría", "MedioPago", "EstadoPago", "AplicaPagoDeuda", "Deuda", "TipoPagoDeuda", "NotasPagoDeuda", "Participante", "Estado");
    static final List<String> INCOME_HEADERS = List.of("Fecha", "Descripción", "Categoría", "Monto", "Participante", "Cuenta financiera", "Estado", "Año periodo", "Mes periodo");
    static final List<String> DEBT_HEADERS = List.of("Nombre", "Descripción", "Capital", "SaldoPendiente", "NumeroCuotas", "ValorCuota", "FechaInicio", "FechaVencimiento", "Participante", "Notas", "Estado", "Modalidad", "TasaInteresMensual");
    static final List<String> BUDGET_HEADERS = List.of("Año", "Mes", "NombrePresupuesto", "Categoría", "NombreSubpresupuesto", "Valor", "Participante");
    static final List<String> CATEGORY_HEADERS = List.of("Nombre", "Tipo", "Descripción", "Estado", "CategoriaPadre");
    static final List<String> PM_HEADERS = List.of("Nombre", "Tipo", "Descripción", "Estado");

    @Autowired ImportBatchPort port;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestCurrentUserProvider users;
    @Autowired FailingCreateIncomePort failingIncomePort;
    @Autowired ImportBatchCleanupJob cleanupJob;
    @Autowired RegisterDebtPaymentPort manualDebtPayments;

    @AfterEach
    void reset() {
        failingIncomePort.reset();
        RequestIdempotencyContext.clear();
        users.clear();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    record Fx(Long accountId, Long adminUser, Long admin, Long memberUser, Long member, Long otherAccountId, Long otherAdminUser, Long otherAdmin,
              String expenseCategory, String incomeCategory, String paymentMethod, Long financialAccountId) {
    }

    Fx fixture() {
        String n = String.valueOf(System.nanoTime());
        Long adminUser = user("admin-" + n);
        Long admin = participant(adminUser, "Admin " + n);
        Long memberUser = user("member-" + n);
        Long member = participant(memberUser, "Miembro " + n);
        Long account = account("Cuenta " + n, admin, member);
        Long otherUser = user("other-" + n);
        Long other = participant(otherUser, "Otro " + n);
        Long otherAccount = account("Otra " + n, other, null);
        String expenseCategory = "Alimentación " + n;
        String incomeCategory = "Salario " + n;
        String method = "Efectivo " + n;
        category(account, expenseCategory, "EXPENSE");
        category(account, incomeCategory, "INCOME");
        jdbc.update("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, 'CASH', 'ACTIVE')", account, method, method.toLowerCase());
        Long fa = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, status) VALUES (?, ?, ?, 'BANK_ACCOUNT', 'ACTIVE') RETURNING id", Long.class,
                account, "Ahorros " + n, ("Ahorros " + n).toLowerCase());
        return new Fx(account, adminUser, admin, memberUser, member, otherAccount, otherUser, other, expenseCategory, incomeCategory, method, fa);
    }

    Long user(String name) {
        return jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?, 'hash', ?, 'ACTIVE') RETURNING id", Long.class, name + "@example.com", name);
    }

    Long participant(Long userId, String displayName) {
        return jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?, ?, 'ACTIVE') RETURNING id", Long.class, userId, displayName);
    }

    Long account(String name, Long admin, Long member) {
        Long id = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?, 'ACTIVE') RETURNING id", Long.class, name);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?, ?, 'ACCOUNT_ADMIN', 'ACTIVE')", id, admin);
        if (member != null) {
            jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?, ?, 'ACCOUNT_MEMBER', 'ACTIVE')", id, member);
        }
        return id;
    }

    Long category(Long account, String name, String type) {
        return jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, ?, 'ACTIVE') RETURNING id", Long.class, account, name, name.toLowerCase(), type);
    }

    void asAdmin(Fx fx) {
        users.set(fx.adminUser(), fx.admin());
    }

    void asMember(Fx fx) {
        users.set(fx.memberUser(), fx.member());
    }

    ImportBatchView preview(Fx fx, ImportType type, byte[] content) {
        return port.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), type, "archivo.xlsx", content.length, content));
    }

    ImportBatchView confirm(Fx fx, ImportBatchView batch, String key, boolean acceptDuplicates, boolean omitInvalid) {
        return port.confirm(new ImportBatchPort.ConfirmCommand(fx.accountId(), ImportType.valueOf(batch.importType()), batch.batchId(), acceptDuplicates, omitInvalid, key));
    }

    String key() {
        return "key-" + System.nanoTime();
    }

    long count(String tableAndWhere) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + tableAndWhere, Long.class);
    }

    static List<Object> row(Object... values) {
        return java.util.Arrays.asList(values);
    }

    byte[] expenses(Fx fx, List<Object>... rows) {
        return TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(rows));
    }

    List<Object> expense(Fx fx, String date, String description, Object amount, String status) {
        return row(LocalDate.parse(date), description, amount, fx.expenseCategory(), fx.paymentMethod(), "PAID", "NO", null, null, null, null, status);
    }

    List<Object> income(Fx fx, String date, String description, Object amount, String financialAccount, String status, Object year, Object month) {
        return row(LocalDate.parse(date), description, fx.incomeCategory(), amount, null, financialAccount, status, year, month);
    }

    // ------------------------------------------------------------------------------------------------ expenses

    @Test
    void expensesPreviewDoesNotPersistAndConfirmCreatesThemOnceWithAuditAndFileDuplicateDetection() {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] file = expenses(fx, expense(fx, "2026-03-12", "Mercado", 185000.5, null), expense(fx, "2026-03-13", "Taxi", 20000, "ACTIVE"));
        long before = count("expenses WHERE account_id = " + fx.accountId());

        ImportBatchView preview = preview(fx, ImportType.EXPENSES, file);
        assertThat(preview.status()).isEqualTo("PREVIEW");
        assertThat(preview.importType()).isEqualTo("EXPENSES");
        assertThat(preview.totalRows()).isEqualTo(2);
        assertThat(preview.validRows()).isEqualTo(2);
        assertThat(preview.invalidRows()).isZero();
        assertThat(preview.expiresAt()).isAfter(Instant.now().plusSeconds(23 * 3600));
        assertThat(preview.fileSha256()).hasSize(64);
        assertThat(preview.alreadyImported()).isNull();
        assertThat(preview.result()).isNull();
        assertThat(preview.rows().getFirst().values()).containsEntry("Descripción", "Mercado").containsEntry("Fecha", "2026-03-12").containsEntry("Monto", "185000.5");
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).as("preview creates no financial record").isEqualTo(before);

        String key = key();
        ImportBatchView confirmed = confirm(fx, preview, key, false, false);
        assertThat(confirmed.status()).isEqualTo("CONFIRMED");
        assertThat(confirmed.result()).isEqualTo(new ImportBatchView.Result(2, 0, 0));
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(before + 2);
        assertThat(count("audit_events WHERE event_type = 'IMPORT_BATCH_CONFIRMED' AND aggregate_id = " + preview.batchId() + " AND account_id = " + fx.accountId())).isEqualTo(1);
        String metadata = jdbc.queryForObject("SELECT metadata_json::text FROM audit_events WHERE event_type = 'IMPORT_BATCH_CONFIRMED' AND aggregate_id = ?", String.class, preview.batchId());
        assertThat(metadata).contains(preview.fileSha256()).contains("\"imported\": 2");
        assertThat(jdbc.queryForObject("SELECT file_bytes IS NULL FROM import_batches WHERE id = ?", Boolean.class, preview.batchId())).as("the file is not retained after confirming").isTrue();

        // same key => same response, nothing duplicated, no second audit
        ImportBatchView replay = confirm(fx, preview, key, false, false);
        assertThat(replay).usingRecursiveComparison().isEqualTo(confirmed);
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(before + 2);
        assertThat(count("audit_events WHERE event_type = 'IMPORT_BATCH_CONFIRMED' AND aggregate_id = " + preview.batchId())).isEqualTo(1);
        // same key, other options => conflict; other key => already confirmed
        assertThatThrownBy(() -> confirm(fx, preview, key, true, false)).isInstanceOf(ConflictException.class).extracting("code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThatThrownBy(() -> confirm(fx, preview, key(), false, false)).isInstanceOf(ConflictException.class).extracting("code").isEqualTo("IMPORT_BATCH_ALREADY_CONFIRMED");

        // the same file again: preview reports it, confirm rejects it
        ImportBatchView again = preview(fx, ImportType.EXPENSES, file);
        assertThat(again.alreadyImported()).isNotNull();
        assertThat(again.alreadyImported().batchId()).isEqualTo(preview.batchId());
        assertThatThrownBy(() -> confirm(fx, again, key(), true, false)).isInstanceOf(ConflictException.class).extracting("code").isEqualTo("IMPORT_FILE_ALREADY_IMPORTED");
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(before + 2);
        assertThat(port.get(fx.accountId(), ImportType.EXPENSES, preview.batchId()).status()).isEqualTo("CONFIRMED");
    }

    @Test
    void cancelledExpenseIsNeverActiveAndCancelledDebtPaymentIsRejected() {
        Fx fx = fixture();
        asAdmin(fx);
        Long debtId = debt(fx, "Préstamo", "1000.00", "1000.00");
        byte[] file = TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(
                expense(fx, "2026-03-12", "Anulado", 100, "CANCELLED"),
                expense(fx, "2026-03-13", "Vigente", 200, "ACTIVE"),
                row(LocalDate.parse("2026-03-14"), "Pago anulado", 50, fx.expenseCategory(), fx.paymentMethod(), "PAID", "SI", "Préstamo (#" + debtId + ")", "INSTALLMENT", null, null, "CANCELLED")));
        ImportBatchView preview = preview(fx, ImportType.EXPENSES, file);
        assertThat(preview.rows().get(2).valid()).isFalse();
        assertThat(preview.rows().get(2).errors().getFirst().code()).isEqualTo("IMPORT_DEBT_PAYMENT_CANCELLED_NOT_ALLOWED");
        assertThat(preview.rows().get(2).errors().getFirst().column()).isEqualTo("Estado");
        assertThat(preview.rows().get(2).errors().getFirst().message()).startsWith("Fila 4, columna «Estado»");

        confirm(fx, preview, key(), false, true);
        assertThat(jdbc.queryForObject("SELECT status FROM expenses WHERE account_id = ? AND description = 'Anulado'", String.class, fx.accountId())).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM expenses WHERE account_id = ? AND description = 'Vigente'", String.class, fx.accountId())).isEqualTo("ACTIVE");
        assertThat(count("audit_events WHERE event_type = 'EXPENSE_CANCELLED' AND account_id = " + fx.accountId())).isEqualTo(1);
    }

    @Test
    void debtPaymentRowRegistersThePaymentAndItsExpenseOnceAndCumulativeOverpaymentIsAnError() {
        Fx fx = fixture();
        asAdmin(fx);
        Long debtId = debt(fx, "Préstamo carro", "500.00", "500.00");
        String label = "Préstamo carro (#" + debtId + ")";
        byte[] file = TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(
                row(LocalDate.parse("2026-03-14"), "Cuota 1", 300, fx.expenseCategory(), fx.paymentMethod(), "PAID", "SI", label, "INSTALLMENT", "nota", null, null),
                row(LocalDate.parse("2026-03-15"), "Cuota 2", 300, fx.expenseCategory(), fx.paymentMethod(), "PAID", "SI", label, "CAPITAL_PAYMENT", null, null, null)));
        ImportBatchView preview = preview(fx, ImportType.EXPENSES, file);
        assertThat(preview.rows().get(0).valid()).isTrue();
        assertThat(preview.rows().get(1).valid()).isFalse();
        assertThat(preview.rows().get(1).errors().getFirst().code()).isEqualTo("IMPORT_DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE");

        confirm(fx, preview, key(), false, true);
        assertThat(count("debt_payments WHERE account_id = " + fx.accountId() + " AND debt_id = " + debtId)).isEqualTo(1);
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND description = 'Cuota 1'")).as("one expense for the payment, no technical duplicate").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", BigDecimal.class, debtId)).isEqualByComparingTo("200.00");
    }

    @Test
    void legacyExpenseTemplateWithMojibakeHeadersAndReorderedColumnsStillImportsByName() {
        Fx fx = fixture();
        asAdmin(fx);
        // Cabeceras antiguas (mojibake) y columnas reordenadas: se resuelven por nombre, no por posición.
        byte[] file = TestWorkbooks.workbook("Gastos",
                List.of("Monto", "Fecha", "CategorÃ­a", "DescripciÃ³n", "EstadoPago", "MedioPago"),
                List.of(row(1500, LocalDate.parse("2026-04-02"), fx.expenseCategory(), "Gasto antiguo", "PAID", fx.paymentMethod())));
        ImportBatchView preview = preview(fx, ImportType.EXPENSES, file);
        assertThat(preview.validRows()).isEqualTo(1);
        assertThat(preview.rows().getFirst().values()).containsEntry("Descripción", "Gasto antiguo").containsEntry("Monto", "1500");
        confirm(fx, preview, key(), false, false);
        assertThat(jdbc.queryForObject("SELECT amount FROM expenses WHERE account_id = ? AND description = 'Gasto antiguo'", BigDecimal.class, fx.accountId())).isEqualByComparingTo("1500");
    }

    @Test
    void missingRequiredHeaderIsAClearTemplateError() {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] file = TestWorkbooks.workbook(List.of("Fecha", "Monto"), List.of(row(LocalDate.parse("2026-04-02"), 10)));
        assertThatThrownBy(() -> preview(fx, ImportType.EXPENSES, file)).isInstanceOf(BusinessRuleViolationException.class)
                .hasMessageContaining("Falta la cabecera obligatoria").hasMessageContaining("«Descripción»")
                .extracting("code").isEqualTo("IMPORT_TEMPLATE_INVALID");
    }

    // ------------------------------------------------------------------------------------------------ incomes

    @Test
    void incomesImportWithFinancialAccountExplicitPeriodCancelledStatusAndPossibleDuplicates() {
        Fx fx = fixture();
        asAdmin(fx);
        String fa = jdbc.queryForObject("SELECT name FROM financial_accounts WHERE id = ?", String.class, fx.financialAccountId());
        // existing income => the first row is a possible duplicate (warning, not an error)
        CreateIncomeCommand existing = new CreateIncomeCommand(fx.accountId(), fx.admin(), jdbc.queryForObject("SELECT id FROM categories WHERE account_id = ? AND name = ?", Long.class, fx.accountId(), fx.incomeCategory()),
                "Salario marzo", com.easyfinance.shared.domain.Money.cop(new BigDecimal("3500000")), LocalDate.parse("2026-03-05"));
        failingIncomePort.delegate.createIncome(existing);
        byte[] file = TestWorkbooks.workbook(INCOME_HEADERS, List.of(
                income(fx, "2026-03-05", "  salario   MARZO ", 3500000, fa, "ACTIVE", null, null),
                income(fx, "2026-03-06", "Bono", 100000, null, "CANCELLED", 2026, 12)));
        ImportBatchView preview = preview(fx, ImportType.INCOMES, file);
        assertThat(preview.validRows()).isEqualTo(2);
        assertThat(preview.possibleDuplicateRows()).isEqualTo(1);
        assertThat(preview.rows().getFirst().warnings()).extracting("code").containsExactly("POSSIBLE_DUPLICATE");
        assertThat(preview.rows().getFirst().valid()).isTrue();

        assertThatThrownBy(() -> confirm(fx, preview, key(), false, false)).isInstanceOf(ConflictException.class)
                .extracting("code").isEqualTo("IMPORT_POSSIBLE_DUPLICATES_NOT_ACCEPTED");
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).isEqualTo(1);

        ImportBatchView confirmed = confirm(fx, preview, key(), true, false);
        assertThat(confirmed.result().imported()).isEqualTo(2);
        var rows = jdbc.queryForList("SELECT description, status, financial_account_id, assigned_period_year, assigned_period_month FROM incomes WHERE account_id = ? AND description <> 'Salario marzo' OR (account_id = ? AND financial_account_id IS NOT NULL) ORDER BY id",
                fx.accountId(), fx.accountId());
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("financial_account_id")).isEqualTo(fx.financialAccountId());
        assertThat(rows.get(1).get("status")).isEqualTo("CANCELLED");
        assertThat(rows.get(1).get("assigned_period_year")).isEqualTo(2026);
        assertThat(count("audit_events WHERE event_type = 'INCOME_CANCELLED' AND account_id = " + fx.accountId())).isEqualTo(1);
    }

    @Test
    void invalidIncomeRowsBlockConfirmUnlessOmittedAndErrorsCarryRowColumnAndReason() {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] file = TestWorkbooks.workbook(INCOME_HEADERS, List.of(
                income(fx, "2026-03-05", "Bueno", 1000, null, null, null, null),
                row("no es fecha", "Malo", fx.incomeCategory(), -5, null, "Cuenta inexistente", null, 2026, null),
                row(LocalDate.parse("2026-03-07"), "Con fórmula", fx.incomeCategory(), "=1+1", null, null, null, null, null)));
        ImportBatchView preview = preview(fx, ImportType.INCOMES, file);
        assertThat(preview.invalidRows()).isEqualTo(2);
        var bad = preview.rows().get(1);
        assertThat(bad.errors()).extracting("column").contains("Fecha", "Monto", "Cuenta financiera", "Mes periodo");
        assertThat(bad.errors()).allSatisfy(e -> assertThat(e.message()).startsWith("Fila 3"));
        assertThat(preview.rows().get(2).errors()).extracting("code").containsExactly("FORMULA_NOT_ALLOWED");

        assertThatThrownBy(() -> confirm(fx, preview, key(), false, false)).isInstanceOf(BusinessRuleViolationException.class)
                .extracting("code").isEqualTo("IMPORT_HAS_INVALID_ROWS");
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).isZero();

        ImportBatchView confirmed = confirm(fx, preview, key(), false, true);
        assertThat(confirmed.result()).isEqualTo(new ImportBatchView.Result(1, 2, 0));
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).isEqualTo(1);
    }

    @Test
    void failureAfterTheFirstRowRollsBackTheWholeConfirm() {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] file = TestWorkbooks.workbook(INCOME_HEADERS, List.of(income(fx, "2026-03-05", "Uno", 1000, null, null, null, null), income(fx, "2026-03-06", "Dos", 2000, null, null, null, null)));
        ImportBatchView preview = preview(fx, ImportType.INCOMES, file);
        failingIncomePort.failAfterInvocation(2);

        assertThatThrownBy(() -> confirm(fx, preview, key(), false, false)).isInstanceOf(BusinessRuleViolationException.class)
                .hasMessageContaining("Fila 3").extracting("code").isEqualTo("IMPORT_CONFIRMATION_FAILED");

        assertThat(count("incomes WHERE account_id = " + fx.accountId())).as("all-or-nothing").isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM import_batches WHERE id = ?", String.class, preview.batchId())).isEqualTo("PREVIEW");
        assertThat(count("audit_events WHERE event_type = 'IMPORT_BATCH_CONFIRMED' AND aggregate_id = " + preview.batchId())).isZero();
        failingIncomePort.reset();
        assertThat(confirm(fx, preview, key(), false, false).result().imported()).as("the batch can be confirmed after the failure").isEqualTo(2);
    }

    // ------------------------------------------------------------------------------------------------ debts

    @Test
    void debtsImportStandardInterestOnlyAndCancelled() {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] file = TestWorkbooks.workbook(DEBT_HEADERS, List.of(
                row("Préstamo vehículo", "Banco", 12000000, 9000000, 24, 620000, LocalDate.parse("2026-01-15"), LocalDate.parse("2028-01-15"), null, "n", null, "STANDARD", null),
                row("Préstamo familiar", null, 5000000, null, null, null, LocalDate.parse("2026-02-01"), null, null, null, null, "INTEREST_ONLY", "1.5%"),
                row("Deuda anulada", null, 1000, null, null, null, LocalDate.parse("2026-02-01"), null, null, null, "CANCELLED", null, null),
                row("Estándar con tasa", null, 1000, null, null, null, LocalDate.parse("2026-02-01"), null, null, null, null, "STANDARD", "2%"),
                row("Solo intereses sin tasa", null, 1000, null, null, null, LocalDate.parse("2026-02-01"), null, null, null, null, "INTEREST_ONLY", null)));
        ImportBatchView preview = preview(fx, ImportType.DEBTS, file);
        assertThat(preview.validRows()).isEqualTo(3);
        assertThat(preview.rows().get(3).errors().getFirst().code()).isEqualTo("DEBT_FIELD_ONLY_INTEREST_ONLY");
        assertThat(preview.rows().get(4).errors().getFirst().code()).isEqualTo("REQUIRED");
        long debtsBefore = count("debts WHERE account_id = " + fx.accountId());

        confirm(fx, preview, key(), false, true);
        assertThat(count("debts WHERE account_id = " + fx.accountId())).isEqualTo(debtsBefore + 3);
        var standard = jdbc.queryForMap("SELECT total_amount, remaining_amount, installment_count, state, repayment_mode FROM debts WHERE account_id = ? AND name = 'Préstamo vehículo'", fx.accountId());
        assertThat((BigDecimal) standard.get("remaining_amount")).isEqualByComparingTo("9000000");
        assertThat(standard.get("installment_count")).isEqualTo(24);
        var interestOnly = jdbc.queryForMap("SELECT repayment_mode, periodic_interest_rate, state FROM debts WHERE account_id = ? AND name = 'Préstamo familiar'", fx.accountId());
        assertThat(interestOnly.get("repayment_mode")).isEqualTo("INTEREST_ONLY");
        assertThat((BigDecimal) interestOnly.get("periodic_interest_rate")).isEqualByComparingTo("0.015");
        assertThat(jdbc.queryForObject("SELECT state FROM debts WHERE account_id = ? AND name = 'Deuda anulada'", String.class, fx.accountId())).isEqualTo("CANCELLED");
        assertThat(count("debt_payments WHERE account_id = " + fx.accountId())).as("no payment history is fabricated").isZero();

        // same name + capital + start date => possible duplicate warning
        ImportBatchView second = preview(fx, ImportType.DEBTS, TestWorkbooks.workbook(DEBT_HEADERS, List.of(
                row("  préstamo VEHICULO", null, 12000000, null, null, null, LocalDate.parse("2026-01-15"), null, null, null, null, null, null))));
        assertThat(second.possibleDuplicateRows()).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------------ budgets / catalogs

    @Test
    void annualBudgetCreatesTwelveMonthsOnceAndNeverOverwrites() {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] file = TestWorkbooks.workbook(BUDGET_HEADERS, List.of(
                row(2027, "Todos", "Presupuesto 2027", fx.expenseCategory(), "Mercado", 800000, null),
                row(2027, "Diciembre", null, fx.expenseCategory(), "Mercado", 1200000, null)));
        ImportBatchView preview = preview(fx, ImportType.BUDGETS, file);
        assertThat(preview.validRows()).isEqualTo(2);
        assertThat(count("budgets WHERE account_id = " + fx.accountId())).isZero();

        ImportBatchView confirmed = confirm(fx, preview, key(), false, false);
        assertThat(confirmed.result().imported()).isEqualTo(12);
        assertThat(count("budgets WHERE account_id = " + fx.accountId() + " AND year = 2027")).isEqualTo(12);
        assertThat(count("sub_budgets WHERE account_id = " + fx.accountId())).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT sb.planned_amount FROM sub_budgets sb JOIN budgets b ON b.id = sb.budget_id WHERE b.account_id = ? AND b.month = 12", BigDecimal.class, fx.accountId())).isEqualByComparingTo("1200000");
        assertThat(count("audit_events WHERE event_type = 'IMPORT_BATCH_CONFIRMED' AND account_id = " + fx.accountId())).isEqualTo(1);

        ImportBatchView other = preview(fx, ImportType.BUDGETS, TestWorkbooks.workbook(BUDGET_HEADERS, List.of(row(2027, null, null, fx.expenseCategory(), "Otro", 1, null))));
        assertThat(other.validRows()).isZero();
        assertThat(other.rows().getFirst().errors()).extracting("code").containsExactly("ANNUAL_BUDGET_MONTH_ALREADY_EXISTS");
        assertThatThrownBy(() -> confirm(fx, other, key(), false, true)).isInstanceOf(BusinessRuleViolationException.class).extracting("code").isEqualTo("IMPORT_NO_VALID_ROWS");
        assertThat(count("budgets WHERE account_id = " + fx.accountId())).isEqualTo(12);
    }

    @Test
    void categoriesAndPaymentMethodsRejectExistingAndSupportParentAndInactiveStatus() {
        Fx fx = fixture();
        asAdmin(fx);
        ImportBatchView categories = preview(fx, ImportType.CATEGORIES, TestWorkbooks.workbook(CATEGORY_HEADERS, List.of(
                row("Hogar " + fx.accountId(), "GASTO", "d", "ACTIVO", null),
                row("Hijo " + fx.accountId(), "GASTO", null, "INACTIVO", "Hogar " + fx.accountId()),
                row(fx.expenseCategory(), "GASTO", null, null, null),
                row("Hogar " + fx.accountId(), "GASTO", null, null, null))));
        assertThat(categories.rows().get(1).valid()).as("a parent created in the same file is not resolvable").isFalse();
        assertThat(categories.rows().get(2).errors().getFirst().code()).isEqualTo("CATEGORY_ALREADY_EXISTS");
        assertThat(categories.rows().get(3).errors().getFirst().code()).isEqualTo("CATEGORY_DUPLICATED_IN_FILE");
        ImportBatchView ok = preview(fx, ImportType.CATEGORIES, TestWorkbooks.workbook(CATEGORY_HEADERS, List.of(
                row("Hogar " + fx.accountId(), "GASTO", "d", "ACTIVO", null), row("Ingreso extra " + fx.accountId(), "INGRESO", null, "INACTIVO", null))));
        confirm(fx, ok, key(), false, false);
        assertThat(jdbc.queryForObject("SELECT status FROM categories WHERE account_id = ? AND name = ?", String.class, fx.accountId(), "Ingreso extra " + fx.accountId())).isEqualTo("INACTIVE");
        ImportBatchView withParent = preview(fx, ImportType.CATEGORIES, TestWorkbooks.workbook(CATEGORY_HEADERS, List.of(row("Hijo " + fx.accountId(), "GASTO", null, null, "Hogar " + fx.accountId()))));
        assertThat(withParent.validRows()).isEqualTo(1);
        confirm(fx, withParent, key(), false, false);
        assertThat(jdbc.queryForObject("SELECT parent_category_id IS NOT NULL FROM categories WHERE account_id = ? AND name = ?", Boolean.class, fx.accountId(), "Hijo " + fx.accountId())).isTrue();

        ImportBatchView methods = preview(fx, ImportType.PAYMENT_METHODS, TestWorkbooks.workbook(PM_HEADERS, List.of(
                row("Nequi " + fx.accountId(), "BilleteraDigital", null, "ACTIVO"), row(fx.paymentMethod(), "Efectivo", null, null), row("Raro", "Cheque", null, null))));
        assertThat(methods.validRows()).isEqualTo(1);
        assertThat(methods.rows().get(1).errors().getFirst().code()).isEqualTo("PAYMENT_METHOD_ALREADY_EXISTS");
        assertThat(methods.rows().get(2).errors().getFirst().code()).isEqualTo("INVALID_VALUE");
        confirm(fx, methods, key(), false, true);
        assertThat(jdbc.queryForObject("SELECT type FROM payment_methods WHERE account_id = ? AND name = ?", String.class, fx.accountId(), "Nequi " + fx.accountId())).isEqualTo("DIGITAL_WALLET");
    }

    // ------------------------------------------------------------------------------------------------ templates

    @Test
    void everyGeneratedTemplateRoundTripsThroughPreviewAndExposesCurrentCatalogs() throws Exception {
        Fx fx = fixture();
        asAdmin(fx);
        for (ImportType type : ImportType.values()) {
            TemplateFile template = port.template(fx.accountId(), type);
            assertThat(template.filename()).endsWith(".xlsx");
            try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template.content()))) {
                assertThat(wb.getSheetName(0)).isEqualTo("Instrucciones");
                assertThat(wb.getSheet("Plantilla")).isNotNull();
                assertThat(wb.getSheet("Ejemplo")).isNotNull();
                assertThat(wb.isSheetHidden(wb.getSheetIndex("Valores"))).isTrue();
                assertThat(wb.getSheet("Plantilla").getLastRowNum()).as("the importable sheet has headers only").isZero();
                assertThat(wb.getSheet("Ejemplo").getLastRowNum()).isPositive();
                assertThat(wb.getSheet("Plantilla").getRow(0).getCell(0).getStringCellValue()).doesNotContain("Ã");
            }
            // un libro con solo la hoja Plantilla vacía no tiene filas: se rechaza como archivo vacío, nunca importa las filas del Ejemplo
            assertThatThrownBy(() -> preview(fx, type, template.content())).isInstanceOf(BusinessRuleViolationException.class).extracting("code").isEqualTo("IMPORT_EMPTY_FILE");
        }
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(port.template(fx.accountId(), ImportType.EXPENSES).content()))) {
            Sheet values = wb.getSheet("Valores");
            List<String> catalogs = new ArrayList<>();
            for (Row r : values) {
                r.forEach(c -> catalogs.add(c.getStringCellValue()));
            }
            assertThat(catalogs).contains("Categorías de gasto", fx.expenseCategory(), fx.paymentMethod());
        }
    }

    @Test
    void filledGeneratedTemplateImports() throws Exception {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] template = port.template(fx.accountId(), ImportType.EXPENSES).content();
        byte[] filled;
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(template)); var out = new java.io.ByteArrayOutputStream()) {
            Row row = wb.getSheet("Plantilla").createRow(1);
            row.createCell(0).setCellValue(LocalDate.parse("2026-05-01"));
            row.createCell(1).setCellValue("Desde plantilla");
            row.createCell(2).setCellValue(12345.67);
            row.createCell(3).setCellValue(fx.expenseCategory());
            row.createCell(4).setCellValue(fx.paymentMethod());
            row.createCell(5).setCellValue("PAID");
            wb.write(out);
            filled = out.toByteArray();
        }
        ImportBatchView preview = preview(fx, ImportType.EXPENSES, filled);
        assertThat(preview.validRows()).isEqualTo(1);
        assertThat(confirm(fx, preview, key(), false, false).result().imported()).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------------ security / isolation / lifecycle

    @Test
    void rolesAndAccountIsolationAreEnforced() {
        Fx fx = fixture();
        Fx other = fixture();
        asAdmin(fx);
        byte[] expensesFile = expenses(fx, expense(fx, "2026-03-12", "Mercado", 100, null));
        ImportBatchView batch = preview(fx, ImportType.EXPENSES, expensesFile);

        asMember(fx);
        assertThat(preview(fx, ImportType.EXPENSES, expensesFile).validRows()).as("members can import expenses").isEqualTo(1);
        assertThat(port.template(fx.accountId(), ImportType.EXPENSES).content()).isNotEmpty();
        for (ImportType adminOnly : List.of(ImportType.CATEGORIES, ImportType.PAYMENT_METHODS, ImportType.BUDGETS)) {
            assertThatThrownBy(() -> port.template(fx.accountId(), adminOnly)).isInstanceOf(ForbiddenOperationException.class).extracting("code").isEqualTo("ACCOUNT_ADMIN_REQUIRED");
            assertThatThrownBy(() -> preview(fx, adminOnly, expensesFile)).isInstanceOf(ForbiddenOperationException.class);
        }

        // another account's admin cannot read or confirm this batch, nor use this account
        users.set(other.adminUser(), other.admin());
        assertThatThrownBy(() -> port.get(fx.accountId(), ImportType.EXPENSES, batch.batchId())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> confirm(fx, batch, key(), false, false)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> port.get(other.accountId(), ImportType.EXPENSES, batch.batchId())).isInstanceOf(NotFoundException.class).extracting("code").isEqualTo("IMPORT_BATCH_NOT_FOUND");
        // the type is part of the lookup
        asAdmin(fx);
        assertThatThrownBy(() -> port.get(fx.accountId(), ImportType.INCOMES, batch.batchId())).isInstanceOf(NotFoundException.class);
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isZero();
    }

    @Test
    void confirmRequiresAnIdempotencyKey() {
        Fx fx = fixture();
        asAdmin(fx);
        ImportBatchView batch = preview(fx, ImportType.EXPENSES, expenses(fx, expense(fx, "2026-03-12", "Mercado", 100, null)));
        for (String bad : new String[]{null, "", "   ", "short"}) {
            assertThatThrownBy(() -> confirm(fx, batch, bad, false, false)).isInstanceOf(BusinessRuleViolationException.class).extracting("code").isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        }
    }

    @Test
    void invalidFilesAreRejectedByRealFormat() {
        Fx fx = fixture();
        asAdmin(fx);
        assertThatThrownBy(() -> port.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), ImportType.EXPENSES, "x.xlsx", 5, "hello".getBytes()))).extracting("code").isEqualTo("IMPORT_FILE_INVALID_TYPE");
        assertThatThrownBy(() -> port.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), ImportType.EXPENSES, "x.xls", 5, new byte[]{'P', 'K', 3, 4, 0}))).extracting("code").isEqualTo("IMPORT_FILE_INVALID_TYPE");
        assertThatThrownBy(() -> port.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), ImportType.EXPENSES, "x.xlsx", 0, new byte[0]))).extracting("code").isEqualTo("IMPORT_FILE_REQUIRED");
        assertThatThrownBy(() -> port.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), ImportType.EXPENSES, "x.xlsx", 99_000_000L, new byte[]{1}))).extracting("code").isEqualTo("IMPORT_FILE_TOO_LARGE");
        assertThat(count("import_batches WHERE account_id = " + fx.accountId())).isZero();
    }

    @Test
    void previewBatchesExpireAndAreCleanedUp() {
        Fx fx = fixture();
        asAdmin(fx);
        ImportBatchView batch = preview(fx, ImportType.EXPENSES, expenses(fx, expense(fx, "2026-03-12", "Mercado", 100, null)));
        ImportBatchView confirmedBatch = preview(fx, ImportType.EXPENSES, expenses(fx, expense(fx, "2026-03-13", "Otro", 100, null)));
        confirm(fx, confirmedBatch, key(), false, false);
        jdbc.update("UPDATE import_batches SET expires_at = ? WHERE id = ?", Timestamp.from(Instant.now().minusSeconds(60)), batch.batchId());

        cleanupJob.cleanup(Instant.now());
        assertThat(jdbc.queryForObject("SELECT status FROM import_batches WHERE id = ?", String.class, batch.batchId())).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT file_bytes IS NULL AND preview_rows IS NULL FROM import_batches WHERE id = ?", Boolean.class, batch.batchId())).isTrue();
        assertThatThrownBy(() -> confirm(fx, batch, key(), false, false)).isInstanceOf(ConflictException.class).extracting("code").isEqualTo("IMPORT_BATCH_EXPIRED");
        assertThat(jdbc.queryForObject("SELECT status FROM import_batches WHERE id = ?", String.class, confirmedBatch.batchId())).as("confirmed metadata is kept").isEqualTo("CONFIRMED");
        cleanupJob.cleanup(Instant.now().plusSeconds(8L * 24 * 3600));
        assertThat(count("import_batches WHERE id = " + batch.batchId())).isZero();
        assertThat(count("import_batches WHERE id = " + confirmedBatch.batchId())).isOne();
    }

    @Test
    void expiredByTimestampIsRejectedEvenBeforeTheJobRuns() {
        Fx fx = fixture();
        asAdmin(fx);
        ImportBatchView batch = preview(fx, ImportType.EXPENSES, expenses(fx, expense(fx, "2026-03-12", "Mercado", 100, null)));
        jdbc.update("UPDATE import_batches SET expires_at = ? WHERE id = ?", Timestamp.from(Instant.now().minusSeconds(5)), batch.batchId());
        assertThatThrownBy(() -> confirm(fx, batch, key(), false, false)).isInstanceOf(ConflictException.class).extracting("code").isEqualTo("IMPORT_BATCH_EXPIRED");
    }

    // ------------------------------------------------------------------------------------------------ concurrency

    @Test
    void concurrentConfirmsWithTheSameKeyExecuteOnceAndAllReceiveTheSameResult() throws Exception {
        Fx fx = fixture();
        asAdmin(fx);
        ImportBatchView batch = preview(fx, ImportType.EXPENSES, expenses(fx, expense(fx, "2026-03-12", "Mercado", 100, null), expense(fx, "2026-03-13", "Taxi", 50, null)));
        String key = key();
        List<Object> results = runConcurrently(4, () -> confirm(fx, batch, key, false, false));
        assertThat(results).allSatisfy(r -> assertThat(r).isInstanceOf(ImportBatchView.class));
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(2);
        assertThat(count("audit_events WHERE event_type = 'IMPORT_BATCH_CONFIRMED' AND aggregate_id = " + batch.batchId())).isOne();
    }

    @Test
    void concurrentConfirmsWithDifferentKeysExecuteOnlyOnce() throws Exception {
        Fx fx = fixture();
        asAdmin(fx);
        ImportBatchView batch = preview(fx, ImportType.EXPENSES, expenses(fx, expense(fx, "2026-03-12", "Mercado", 100, null)));
        AtomicInteger counter = new AtomicInteger();
        List<Object> results = runConcurrently(4, () -> confirm(fx, batch, "concurrent-" + counter.incrementAndGet() + "-" + System.nanoTime(), false, false));
        assertThat(results.stream().filter(ImportBatchView.class::isInstance)).hasSize(1);
        assertThat(results.stream().filter(DomainException.class::isInstance)).hasSize(3).allSatisfy(e -> assertThat(((DomainException) e).code()).isEqualTo("IMPORT_BATCH_ALREADY_CONFIRMED"));
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(1);
    }

    private List<Object> runConcurrently(int threads, Callable<ImportBatchView> action) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        return action.call();
                    } catch (Throwable ex) {
                        return ex;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    // ------------------------------------------------------------------------------------------------ fixtures for debts

    Long debt(Fx fx, String name, String total, String remaining) {
        return jdbc.queryForObject("""
                INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state)
                VALUES (?, ?, 'MANUAL', ?, ?, ?, 'COP', ?, 'COP', '2026-01-01', 'ACTIVE') RETURNING id
                """, Long.class, fx.accountId(), fx.admin(), name, new BigDecimal(total), new BigDecimal(total), new BigDecimal(remaining));
    }


    // ------------------------------------------------------------------------------------------------ debt payment parity (imported vs manual)

    /** Everything observable about a debt payment and its financial effects, independent of ids and of the debt it belongs to. */
    Map<String, Object> paymentFootprint(Long debtId) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.putAll(jdbc.queryForMap("SELECT remaining_amount, total_amount, state FROM debts WHERE id = ?", debtId));
        Long paymentId = jdbc.queryForObject("SELECT id FROM debt_payments WHERE debt_id = ?", Long.class, debtId);
        f.put("payments", count("debt_payments WHERE debt_id = " + debtId));
        jdbc.queryForMap("""
                SELECT payment_type, capital_amount, interest_amount, amount, payment_date, notes, status, cashflow_treatment, payment_method_id, participant_id
                FROM debt_payments WHERE id = ?""", paymentId).forEach((k, v) -> f.put("payment." + k, v));
        f.put("expenses.total", count("expenses WHERE source_debt_id = " + debtId + " OR source_debt_payment_id = " + paymentId));
        f.put("expenses.reconciled", count("expenses WHERE reconciled_debt_payment_id = " + paymentId));
        jdbc.queryForMap("""
                SELECT amount, status, source_type, expense_type, payment_state, category_id, payment_method_id, participant_id, description, expense_date,
                       reconciliation_difference_treatment
                FROM expenses WHERE source_debt_payment_id = ?""", paymentId).forEach((k, v) -> f.put("expense." + k, v));
        jdbc.queryForMap("""
                SELECT COUNT(*) AS n, COALESCE(SUM(signed_amount), 0) AS total, MIN(financial_account_id) AS fa, MIN(movement_date) AS d
                FROM v_liquidity_movements WHERE source_type = 'DEBT_PAYMENT' AND source_id = ?""", paymentId).forEach((k, v) -> f.put("liquidity." + k, v));
        f.put("effectiveEvents", count("v_effective_payment_events WHERE event_type = 'DEBT_PAYMENT' AND source_id = " + paymentId));
        f.put("audit.registered", count("audit_events WHERE event_type = 'DEBT_PAYMENT_REGISTERED' AND aggregate_id = " + paymentId));
        return f;
    }

    void linkPaymentMethodToFinancialAccount(Fx fx) {
        Long pm = jdbc.queryForObject("SELECT id FROM payment_methods WHERE account_id = ? AND name = ?", Long.class, fx.accountId(), fx.paymentMethod());
        jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from, status) VALUES (?,?,?,'2025-01-01','ACTIVE')",
                fx.accountId(), pm, fx.financialAccountId());
    }

    @Test
    void importedDebtPaymentsHaveExactlyTheSameFinancialEffectAsTheManualRegistration() {
        Fx fx = fixture();
        asAdmin(fx);
        linkPaymentMethodToFinancialAccount(fx);
        Long categoryId = jdbc.queryForObject("SELECT id FROM categories WHERE account_id = ? AND name = ?", Long.class, fx.accountId(), fx.expenseCategory());
        Long methodId = jdbc.queryForObject("SELECT id FROM payment_methods WHERE account_id = ? AND name = ?", Long.class, fx.accountId(), fx.paymentMethod());
        // (type, amount): partial installment, partial capital payment, and a payment that settles the debt
        Object[][] cases = {{"INSTALLMENT", "400"}, {"CAPITAL_PAYMENT", "250.50"}, {"INSTALLMENT", "1000"}, {"CAPITAL_PAYMENT", "1000"}};
        for (Object[] c : cases) {
            String type = (String) c[0];
            BigDecimal amount = new BigDecimal((String) c[1]);
            Long imported = debt(fx, "Importada " + type + amount, "1000.00", "1000.00");
            Long manual = debt(fx, "Manual " + type + amount, "1000.00", "1000.00");
            byte[] file = TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(row(LocalDate.parse("2026-03-14"), "Pago deuda " + type + amount, amount, fx.expenseCategory(), fx.paymentMethod(),
                    "PAID", "SI", "Importada " + type + amount + " (#" + imported + ")", type, "nota", null, null)));
            ImportBatchView preview = preview(fx, ImportType.EXPENSES, file);
            assertThat(preview.rows().getFirst().valid()).as(type + " " + amount).isTrue();
            confirm(fx, preview, key(), false, false);

            manualDebtPayments.registerDebtPayment(new RegisterDebtPaymentCommand(fx.accountId(), fx.admin(), manual, DebtPaymentType.valueOf(type), Money.cop(amount),
                    Money.zeroCop(), LocalDate.parse("2026-03-14"), "nota", true, categoryId, methodId, "Pago deuda " + type + amount));

            Map<String, Object> importedFootprint = paymentFootprint(imported);
            Map<String, Object> manualFootprint = paymentFootprint(manual);
            assertThat(importedFootprint).as("imported vs manual " + type + " " + amount).isEqualTo(manualFootprint);
            assertThat(importedFootprint.get("payment.capital_amount")).isEqualTo(new BigDecimal(amount.toPlainString()).setScale(2));
            assertThat((BigDecimal) importedFootprint.get("payment.interest_amount")).isEqualByComparingTo("0");
            assertThat(importedFootprint.get("expenses.total")).as("one expense, no technical or reconciled duplicate").isEqualTo(1L);
            assertThat(importedFootprint.get("expenses.reconciled")).isEqualTo(0L);
            assertThat(importedFootprint.get("expense.source_type")).isEqualTo("DEBT_PAYMENT");
            assertThat(importedFootprint.get("liquidity.n")).isEqualTo(1L);
            assertThat((BigDecimal) importedFootprint.get("liquidity.total")).isEqualByComparingTo(amount.negate());
            assertThat(importedFootprint.get("liquidity.fa")).isEqualTo(fx.financialAccountId());
            assertThat(importedFootprint.get("state")).isEqualTo(amount.compareTo(new BigDecimal("1000")) == 0 ? "PAID" : "ACTIVE");
        }
    }

    @Test
    void memberImportingDebtPaymentsIsSubjectToFinancialAccountOwnershipLikeTheManualRegistration() {
        Fx fx = fixture();
        asAdmin(fx);
        linkPaymentMethodToFinancialAccount(fx);
        jdbc.update("UPDATE financial_accounts SET owner_participant_id = ? WHERE id = ?", fx.admin(), fx.financialAccountId());
        Long debtId = debt(fx, "Deuda propiedad", "1000.00", "1000.00");
        String label = "Deuda propiedad (#" + debtId + ")";
        byte[] file = TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(row(LocalDate.parse("2026-03-14"), "Pago miembro", new BigDecimal("300"), fx.expenseCategory(), fx.paymentMethod(),
                "PAID", "SI", label, "CAPITAL_PAYMENT", null, null, null)));

        // MEMBER x cuenta financiera ajena (propietario: admin): el pago importado se rechaza y no se escribe nada
        asMember(fx);
        ImportBatchView foreign = preview(fx, ImportType.EXPENSES, file);
        assertThatThrownBy(() -> confirm(fx, foreign, key(), false, false)).hasMessageContaining("only move money");
        assertThat(count("debt_payments WHERE debt_id = " + debtId)).isZero();
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND description = 'Pago miembro'")).isZero();

        // MEMBER x cuenta financiera propia: el mismo pago se importa con el efecto normal
        jdbc.update("UPDATE financial_accounts SET owner_participant_id = ? WHERE id = ?", fx.member(), fx.financialAccountId());
        byte[] ownFile = TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(row(LocalDate.parse("2026-03-15"), "Pago miembro propio", new BigDecimal("300"), fx.expenseCategory(), fx.paymentMethod(),
                "PAID", "SI", label, "CAPITAL_PAYMENT", null, null, null)));
        confirm(fx, preview(fx, ImportType.EXPENSES, ownFile), key(), false, false);
        assertThat(count("debt_payments WHERE debt_id = " + debtId)).isEqualTo(1);
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND description = 'Pago miembro propio'")).isEqualTo(1);
    }

    @Test
    void interestOnlyDebtsAcceptOnlyCapitalPaymentsAndRejectInstallmentsWithAClearMessage() {
        Fx fx = fixture();
        asAdmin(fx);
        linkPaymentMethodToFinancialAccount(fx);
        ImportBatchView debts = preview(fx, ImportType.DEBTS, TestWorkbooks.workbook(DEBT_HEADERS, List.of(
                row("Préstamo solo intereses", null, 5000, null, null, null, LocalDate.parse("2026-02-01"), null, null, null, null, "INTEREST_ONLY", "1.5%"))));
        confirm(fx, debts, key(), false, false);
        Long debtId = jdbc.queryForObject("SELECT id FROM debts WHERE account_id = ? AND name = 'Préstamo solo intereses'", Long.class, fx.accountId());
        String label = "Préstamo solo intereses (#" + debtId + ")";

        ImportBatchView preview = preview(fx, ImportType.EXPENSES, TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(
                row(LocalDate.parse("2026-03-14"), "Cuota", 100, fx.expenseCategory(), fx.paymentMethod(), "PAID", "SI", label, "INSTALLMENT", null, null, null),
                row(LocalDate.parse("2026-03-15"), "Abono capital", 1200, fx.expenseCategory(), fx.paymentMethod(), "PAID", "SI", label, "CAPITAL_PAYMENT", null, null, null))));
        var installment = preview.rows().get(0);
        assertThat(installment.valid()).isFalse();
        assertThat(installment.errors().getFirst().code()).isEqualTo("IMPORT_DEBT_INTEREST_ONLY_INSTALLMENT_NOT_SUPPORTED");
        assertThat(installment.errors().getFirst().message()).contains("solo intereses").contains("CAPITAL_PAYMENT");
        assertThat(preview.rows().get(1).valid()).isTrue();

        confirm(fx, preview, key(), false, true);
        assertThat(count("debt_payments WHERE debt_id = " + debtId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", BigDecimal.class, debtId)).isEqualByComparingTo("3800.00");
        var payment = jdbc.queryForMap("SELECT payment_type, capital_amount, interest_amount FROM debt_payments WHERE debt_id = ?", debtId);
        assertThat(payment.get("payment_type")).isEqualTo("CAPITAL_PAYMENT");
        assertThat((BigDecimal) payment.get("interest_amount")).isEqualByComparingTo("0");
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND description = 'Abono capital'")).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------------ confirm semantics (all-or-nothing, explicit omission)

    @Test
    void noRowIsEverOmittedWithoutExplicitOmitInvalidRowsAndCountsAddUp() {
        Fx fx = fixture();
        asAdmin(fx);
        byte[] file = expenses(fx, expense(fx, "2026-03-12", "Valida 1", 100, null), expense(fx, "2026-03-13", "Invalida", -5, null), expense(fx, "2026-03-14", "Valida 2", 300, null));
        ImportBatchView preview = preview(fx, ImportType.EXPENSES, file);
        assertThat(preview.invalidRows()).isEqualTo(1);

        assertThatThrownBy(() -> confirm(fx, preview, key(), false, false)).isInstanceOf(BusinessRuleViolationException.class)
                .extracting("code").isEqualTo("IMPORT_HAS_INVALID_ROWS");
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).as("nothing persisted").isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM import_batches WHERE id = ?", String.class, preview.batchId())).isEqualTo("PREVIEW");
        assertThat(count("audit_events WHERE event_type = 'IMPORT_BATCH_CONFIRMED' AND aggregate_id = " + preview.batchId())).isZero();

        ImportBatchView confirmed = confirm(fx, preview, key(), false, true);
        assertThat(confirmed.result()).isEqualTo(new ImportBatchView.Result(2, 1, 0));
        assertThat(confirmed.result().imported() + confirmed.result().omitted() + confirmed.result().rejected()).isEqualTo(preview.totalRows());
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(2);
    }

    @Test
    void rowsThatBecameInvalidSincePreviewNeverImportPartiallyWithoutAuthorization() {
        Fx fx = fixture();
        asAdmin(fx);
        String second = "Tarjeta " + System.nanoTime();
        jdbc.update("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, 'CASH', 'ACTIVE')", fx.accountId(), second, second.toLowerCase());
        byte[] file = TestWorkbooks.workbook(EXPENSE_HEADERS, List.of(
                expense(fx, "2026-03-12", "Con medio original", 100, null),
                row(LocalDate.parse("2026-03-13"), "Con medio que desaparece", 200, fx.expenseCategory(), second, "PAID", "NO", null, null, null, null, null),
                expense(fx, "2026-03-14", "Otra valida", 300, null)));
        ImportBatchView preview = preview(fx, ImportType.EXPENSES, file);
        assertThat(preview.invalidRows()).isZero();
        jdbc.update("UPDATE payment_methods SET status = 'INACTIVE' WHERE account_id = ? AND name = ?", fx.accountId(), second);

        assertThatThrownBy(() -> confirm(fx, preview, key(), false, false)).isInstanceOf(BusinessRuleViolationException.class)
                .hasMessageContaining("dejaron de ser válidas").extracting("code").isEqualTo("IMPORT_HAS_INVALID_ROWS");
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).as("no partial import").isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM import_batches WHERE id = ?", String.class, preview.batchId())).isEqualTo("PREVIEW");

        ImportBatchView confirmed = confirm(fx, preview, key(), false, true);
        assertThat(confirmed.result()).isEqualTo(new ImportBatchView.Result(2, 0, 1));
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(2);
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND description = 'Con medio que desaparece'")).isZero();
    }

    // ------------------------------------------------------------------------------------------------ test configuration

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        FailingCreateIncomePort failingCreateIncomePort(@Qualifier("incomeManagementUseCase") CreateIncomePort delegate) {
            return new FailingCreateIncomePort(delegate);
        }

        @Bean
        @Primary
        TestCurrentUserProvider testCurrentUserProvider() {
            return new TestCurrentUserProvider();
        }
    }

    static class FailingCreateIncomePort implements CreateIncomePort {
        final CreateIncomePort delegate;
        private final AtomicInteger invocation = new AtomicInteger();
        private final AtomicInteger failAfter = new AtomicInteger(-1);

        FailingCreateIncomePort(CreateIncomePort delegate) {
            this.delegate = delegate;
        }

        void failAfterInvocation(int n) {
            invocation.set(0);
            failAfter.set(n);
        }

        void reset() {
            invocation.set(0);
            failAfter.set(-1);
        }

        @Override
        public IncomeResponse createIncome(CreateIncomeCommand command) {
            IncomeResponse response = delegate.createIncome(command);
            if (invocation.incrementAndGet() == failAfter.get()) {
                throw new BusinessRuleViolationException("FORCED_IMPORT_FAILURE", "Forced failure.");
            }
            return response;
        }
    }

    static class TestCurrentUserProvider implements CurrentUserProvider {
        private final AtomicReference<CurrentUser> current = new AtomicReference<>();

        void set(Long userId, Long participantId) {
            current.set(new CurrentUser(userId, participantId, "it@example.com", Set.of("USER"), true));
        }

        void clear() {
            current.set(null);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            return Optional.ofNullable(current.get());
        }
    }
}
