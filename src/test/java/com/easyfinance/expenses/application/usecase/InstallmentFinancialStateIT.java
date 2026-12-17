package com.easyfinance.expenses.application.usecase;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.expenses.application.port.in.ListExpensesPort;
import com.easyfinance.expenses.application.query.ListExpensesQuery;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.domain.model.ExpenseStatus;
import com.easyfinance.expenses.domain.model.ExpenseType;
import com.easyfinance.expenses.domain.model.InstallmentFinancialState;
import com.easyfinance.imports.application.ExportService;
import com.easyfinance.imports.application.port.in.ImportBatchPort;
import com.easyfinance.imports.application.response.ImportBatchView;
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.PageQuery;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-04: Java classification vs SQL filter equivalence, pagination, isolation, batch read and Excel on synthetic data. */
@SpringBootTest(classes = {EasyFinanceApplication.class, InstallmentFinancialStateIT.TestConfig.class})
@ActiveProfiles("test")
@Testcontainers
class InstallmentFinancialStateIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private ListExpensesPort listExpensesPort;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TestCurrentUserProvider currentUser;
    @Autowired
    private ExportService exportService;
    @Autowired
    private ImportBatchPort importBatchPort;

    private record Payment(String capital, String interest, String status) {
    }

    private record Case(String label, String expenseStatus, String amount, String debtState, String total, String remaining,
                        List<Payment> payments, InstallmentFinancialState expected) {
    }

    private static Payment pay(String capital, String interest) {
        return new Payment(capital, interest, "ACTIVE");
    }

    private static Payment cancelled(String capital, String interest) {
        return new Payment(capital, interest, "CANCELLED");
    }

    private static List<Case> matrix() {
        return List.of(
                new Case("sin pagos", "ACTIVE", "1000", "ACTIVE", "1000", "1000", List.of(), InstallmentFinancialState.PENDING),
                new Case("solo intereses", "ACTIVE", "1000", "ACTIVE", "1000", "1000", List.of(pay("0", "50")), InstallmentFinancialState.PENDING),
                new Case("parcial", "ACTIVE", "1000", "ACTIVE", "1000", "600", List.of(pay("400", "10")), InstallmentFinancialState.PARTIALLY_PAID),
                new Case("parcial minimo 0.01", "ACTIVE", "1000", "ACTIVE", "1000", "999.99", List.of(pay("0.01", "0")), InstallmentFinancialState.PARTIALLY_PAID),
                new Case("parcial maximo", "ACTIVE", "1000", "ACTIVE", "1000", "0.01", List.of(pay("999.99", "0")), InstallmentFinancialState.PARTIALLY_PAID),
                new Case("pago cancelado no cuenta (vuelve a pendiente)", "ACTIVE", "1000", "ACTIVE", "1000", "1000", List.of(cancelled("400", "0")), InstallmentFinancialState.PENDING),
                new Case("parcial + cancelado", "ACTIVE", "1000", "ACTIVE", "1000", "700", List.of(pay("300", "0"), cancelled("200", "0")), InstallmentFinancialState.PARTIALLY_PAID),
                new Case("liquidada", "ACTIVE", "1000", "PAID", "1000", "0", List.of(pay("600", "5"), pay("400", "5")), InstallmentFinancialState.SETTLED),
                new Case("deuda cancelada y gasto cancelado", "CANCELLED", "1000", "CANCELLED", "1000", "1000", List.of(), InstallmentFinancialState.NO_ACTIVE_OBLIGATION),
                new Case("deuda cancelada con gasto activo", "ACTIVE", "1000", "CANCELLED", "1000", "1000", List.of(), InstallmentFinancialState.NO_ACTIVE_OBLIGATION),
                new Case("deuda cancelada con capital amortizado", "ACTIVE", "1000", "CANCELLED", "1000", "600", List.of(pay("400", "0")), InstallmentFinancialState.NO_ACTIVE_OBLIGATION),
                new Case("gasto cancelado con deuda activa", "CANCELLED", "1000", "ACTIVE", "1000", "1000", List.of(), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("gasto cancelado con deuda pagada", "CANCELLED", "1000", "PAID", "1000", "0", List.of(pay("1000", "0")), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("sin deuda", "ACTIVE", "1000", null, null, null, List.of(), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("capital original distinto del importe", "ACTIVE", "1000", "ACTIVE", "1200", "1200", List.of(), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("saldo distinto de original - amortizado", "ACTIVE", "1000", "ACTIVE", "1000", "500", List.of(pay("400", "0")), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("capital pagado mayor al original", "ACTIVE", "1000", "ACTIVE", "1000", "0", List.of(pay("1100", "0")), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("deuda pagada con saldo", "ACTIVE", "1000", "PAID", "1000", "100", List.of(pay("900", "0")), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("deuda activa con capital total amortizado", "ACTIVE", "1000", "ACTIVE", "1000", "0", List.of(pay("1000", "0")), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("deuda cancelada con saldo incoherente con el capital pagado", "ACTIVE", "1000", "CANCELLED", "1000", "1000", List.of(pay("400", "0")), InstallmentFinancialState.REQUIRES_REVIEW),
                new Case("deuda cancelada con pago cancelado excluido", "CANCELLED", "1000", "CANCELLED", "1000", "1000", List.of(cancelled("400", "0")), InstallmentFinancialState.NO_ACTIVE_OBLIGATION),
                new Case("deuda pagada sin pagos (saldo 0 sin capital)", "ACTIVE", "1000", "PAID", "1000", "0", List.of(), InstallmentFinancialState.REQUIRES_REVIEW)
        );
    }

    private record Fixture(Long accountId, Long participantId, Long otherParticipantId, Long categoryId, Long paymentMethodId) {
    }

    private Fixture fixture() {
        Long userId = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?, 'h', 'U', 'ACTIVE') RETURNING id", Long.class, "ef04-" + System.nanoTime() + "@example.com");
        Long participantId = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?, 'U', 'ACTIVE') RETURNING id", Long.class, userId);
        Long userId2 = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?, 'h', 'U2', 'ACTIVE') RETURNING id", Long.class, "ef04b-" + System.nanoTime() + "@example.com");
        Long other = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?, 'U2', 'ACTIVE') RETURNING id", Long.class, userId2);
        Long accountId = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?, 'ACTIVE') RETURNING id", Long.class, "EF04 " + System.nanoTime());
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?, ?, 'ACCOUNT_ADMIN', 'ACTIVE')", accountId, participantId);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?, ?, 'ACCOUNT_MEMBER', 'ACTIVE')", accountId, other);
        Long categoryId = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?, 'Tech', ?, 'EXPENSE', 'ACTIVE') RETURNING id", Long.class, accountId, "tech-" + System.nanoTime());
        Long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?, 'Card', ?, 'CREDIT_CARD', 'ACTIVE') RETURNING id", Long.class, accountId, "card-" + System.nanoTime());
        return new Fixture(accountId, participantId, other, categoryId, pm);
    }

    private Long insertExpense(Fixture f, String description, String amount, String type, String status, Long participantId, LocalDate date) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, f.accountId(), f.categoryId(), f.paymentMethodId(), participantId, description, new BigDecimal(amount), date, type.equals("SIMPLE") ? "PAID" : "PENDING", status, type);
    }

    private void insertDebt(Fixture f, Long expenseId, Case c) {
        Long debtId = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, origin_expense_id, source_type, name, total_amount, scheduled_total_amount, remaining_amount, installment_count, installment_amount, installment_currency, start_date, state) VALUES (?,?,?, 'INSTALLMENT_EXPENSE', ?, ?, ?, ?, 4, ?, 'COP', ?, ?) RETURNING id",
                Long.class, f.accountId(), f.participantId(), expenseId, "Deuda " + c.label(), new BigDecimal(c.total()), new BigDecimal(c.total()).multiply(new BigDecimal("1.2")), new BigDecimal(c.remaining()), new BigDecimal(c.total()).multiply(new BigDecimal("0.3")), LocalDate.of(2026, 6, 1), c.debtState());
        for (Payment p : c.payments()) {
            jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, payment_date, status) VALUES (?,?,?, 'INSTALLMENT', ?, ?, ?, ?, ?)",
                    f.accountId(), debtId, f.participantId(), new BigDecimal(p.capital()).add(new BigDecimal(p.interest())), new BigDecimal(p.capital()), new BigDecimal(p.interest()), LocalDate.of(2026, 7, 1), p.status());
        }
    }

    /** Inserts the whole matrix (+ SIMPLE expenses) for one account; returns expected state by expense id. */
    private Map<Long, InstallmentFinancialState> seed(Fixture f) {
        Map<Long, InstallmentFinancialState> expected = new LinkedHashMap<>();
        seedCases(f).forEach((id, c) -> expected.put(id, c.expected()));
        return expected;
    }

    private Map<Long, Case> seedCases(Fixture f) {
        Map<Long, Case> expected = new LinkedHashMap<>();
        int i = 0;
        for (Case c : matrix()) {
            Long participant = i++ % 2 == 0 ? f.participantId() : f.otherParticipantId();
            Long id = insertExpense(f, "Compra " + c.label(), c.amount(), "INSTALLMENT", c.expenseStatus(), participant, LocalDate.of(2026, 5, 1 + i));
            if (c.debtState() != null) {
                insertDebt(f, id, c);
            }
            expected.put(id, c);
        }
        insertExpense(f, "Simple uno", "500", "SIMPLE", "ACTIVE", f.participantId(), LocalDate.of(2026, 5, 3));
        insertExpense(f, "Simple dos", "700", "SIMPLE", "CANCELLED", f.participantId(), LocalDate.of(2026, 5, 4));
        return expected;
    }

    private ListExpensesQuery query(Fixture f, ExpenseStatus status, ExpenseType type, List<InstallmentFinancialState> states, Long participant, String search, int page, int size) {
        return new ListExpensesQuery(f.accountId(), null, null, null, null, participant, null, status, type, search, null, states, new PageQuery(page, size), null);
    }

    private List<ExpenseResponse> all(Fixture f, ExpenseStatus status, List<InstallmentFinancialState> states) {
        return listExpensesPort.listExpenses(query(f, status, null, states, null, null, 0, 100)).content();
    }

    @Test
    void javaClassificationAndSqlFilterAgreeOnEveryCase() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Map<Long, InstallmentFinancialState> expected = seed(f);

        for (ExpenseStatus status : ExpenseStatus.values()) {
            List<ExpenseResponse> unfiltered = all(f, status, null);
            // 1) Java classification (batch) equals the declared expectation, SIMPLE stays null.
            for (ExpenseResponse r : unfiltered) {
                if (r.expenseType().equals("SIMPLE")) {
                    assertThat(r.financialState()).isNull();
                    assertThat(r.installmentDebt()).isNull();
                } else {
                    assertThat(r.financialState()).as(r.description()).isEqualTo(expected.get(r.id()).name());
                }
            }
            // 2) SQL filter returns exactly the Java-classified set for every state.
            for (InstallmentFinancialState state : InstallmentFinancialState.values()) {
                Set<Long> viaJava = unfiltered.stream().filter(r -> state.name().equals(r.financialState())).map(ExpenseResponse::id).collect(Collectors.toSet());
                var viaSql = all(f, status, List.of(state));
                assertThat(viaSql.stream().map(ExpenseResponse::id).collect(Collectors.toSet())).as(status + " " + state).isEqualTo(viaJava);
                assertThat(viaSql).allMatch(r -> state.name().equals(r.financialState()));
                assertThat(listExpensesPort.listExpenses(query(f, status, null, List.of(state), null, null, 0, 100)).totalElements()).isEqualTo(viaJava.size());
            }
        }
        // every declared state is exercised by the matrix
        assertThat(expected.values()).containsAll(List.of(InstallmentFinancialState.values()));
    }

    @Test
    void installmentDebtSummaryExposesCapitalAndInterestOfActivePaymentsOnly() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Long id = insertExpense(f, "Resumen", "1000", "INSTALLMENT", "ACTIVE", f.participantId(), LocalDate.of(2026, 5, 1));
        insertDebt(f, id, new Case("resumen", "ACTIVE", "1000", "ACTIVE", "1000", "700", List.of(pay("300", "40"), cancelled("100", "9")), InstallmentFinancialState.PARTIALLY_PAID));
        var r = all(f, ExpenseStatus.ACTIVE, null).get(0);
        assertThat(r.installmentDebt().originalCapital()).isEqualByComparingTo("1000");
        assertThat(r.installmentDebt().amortizedCapital()).isEqualByComparingTo("300");
        assertThat(r.installmentDebt().pendingCapital()).isEqualByComparingTo("700");
        assertThat(r.installmentDebt().interestPaid()).isEqualByComparingTo("40");
        assertThat(r.installmentDebt().debtState()).isEqualTo("ACTIVE");
        assertThat(r.installmentDebt().consistent()).isTrue();
        assertThat(r.paymentState()).isEqualTo("PENDING");
    }

    @Test
    void paginationTotalsAreComputedInDatabaseAndCombineWithOtherFilters() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Map<Long, InstallmentFinancialState> expected = seed(f);
        var states = List.of(InstallmentFinancialState.PENDING, InstallmentFinancialState.PARTIALLY_PAID);
        long expectedTotal = all(f, ExpenseStatus.ACTIVE, states).size();
        assertThat(expectedTotal).isEqualTo(7);

        List<Long> collected = new ArrayList<>();
        var first = listExpensesPort.listExpenses(query(f, ExpenseStatus.ACTIVE, null, states, null, null, 0, 2));
        assertThat(first.totalElements()).isEqualTo(expectedTotal);
        assertThat(first.totalPages()).isEqualTo((int) Math.ceil(expectedTotal / 2.0));
        for (int p = 0; p < first.totalPages(); p++) {
            collected.addAll(listExpensesPort.listExpenses(query(f, ExpenseStatus.ACTIVE, null, states, null, null, p, 2)).content().stream().map(ExpenseResponse::id).toList());
        }
        assertThat(collected).hasSize((int) expectedTotal).doesNotHaveDuplicates();

        // SIMPLE type with a financial state filter is empty; participant and search combine.
        assertThat(listExpensesPort.listExpenses(query(f, ExpenseStatus.ACTIVE, ExpenseType.SIMPLE, states, null, null, 0, 20)).totalElements()).isZero();
        var byParticipant = listExpensesPort.listExpenses(query(f, ExpenseStatus.ACTIVE, null, states, f.otherParticipantId(), null, 0, 100)).content();
        assertThat(byParticipant).isNotEmpty().allMatch(r -> r.participantId().equals(f.otherParticipantId()));
        var bySearch = listExpensesPort.listExpenses(query(f, ExpenseStatus.ACTIVE, null, states, null, "SOLO INTERESES", 0, 100)).content();
        assertThat(bySearch).hasSize(1).allMatch(r -> r.financialState().equals("PENDING"));
        // without the filter simple expenses are still listed (unchanged behaviour)
        assertThat(all(f, ExpenseStatus.ACTIVE, null).stream().filter(r -> r.expenseType().equals("SIMPLE"))).hasSize(1);
    }

    @Test
    void accountsAreIsolated() {
        Fixture a = fixture();
        Fixture b = fixture();
        currentUser.set(a.participantId());
        Map<Long, InstallmentFinancialState> expectedA = seed(a);
        seed(b);
        var ids = all(a, ExpenseStatus.ACTIVE, List.of(InstallmentFinancialState.values())).stream().map(ExpenseResponse::id).toList();
        assertThat(ids).isNotEmpty().allMatch(expectedA::containsKey);
        var sameDebtCount = jdbc.queryForObject("SELECT COUNT(*) FROM debts WHERE account_id = ?", Long.class, a.accountId());
        assertThat(sameDebtCount).isPositive();
    }

    @Test
    void exportAddsLastColumnAndReimportParserIgnoresIt() throws Exception {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Map<Long, InstallmentFinancialState> expected = seed(f);
        var file = exportService.export(f.accountId(), "expenses", null, null);
        try (var wb = new XSSFWorkbook(new ByteArrayInputStream(file.content()))) {
            Sheet sheet = wb.getSheetAt(0);
            int last = sheet.getRow(0).getLastCellNum() - 1;
            assertThat(last).isEqualTo(12);
            assertThat(sheet.getRow(0).getCell(12).getStringCellValue()).isEqualTo("Estado financiero de compra a cuotas");
            assertThat(sheet.getRow(0).getCell(5).getStringCellValue()).isEqualTo("EstadoPago");
            int simple = 0;
            int installments = 0;
            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                var row = sheet.getRow(i);
                String desc = row.getCell(1).getStringCellValue();
                var cell = row.getCell(12);
                if (desc.startsWith("Simple")) {
                    simple++;
                    assertThat(cell == null || cell.getStringCellValue().isEmpty()).isTrue();
                    assertThat(row.getCell(5).getStringCellValue()).isEqualTo("PAID");
                } else {
                    installments++;
                    assertThat(row.getCell(5).getStringCellValue()).isEqualTo("PENDING");
                    assertThat(InstallmentFinancialState.valueOf(cell.getStringCellValue())).isIn((Object[]) InstallmentFinancialState.values());
                }
            }
            assertThat(simple).isEqualTo(2);
            assertThat(installments).isEqualTo(expected.size());
        }
        // Reimport preview: same rows, EstadoPago untouched, extra column ignored (no state is read from it).
        var rows = importBatchPort.preview(new ImportBatchPort.PreviewCommand(f.accountId(), ImportType.EXPENSES, "x.xlsx", file.content().length, file.content())).rows();
        assertThat(rows).hasSize(expected.size() + 2);
        assertThat(rows).allMatch(r -> r.errors().stream().noneMatch(e -> e.column() != null && e.column().contains("Estado financiero")));
        assertThat(rows.stream().filter(r -> r.values().get("Descripción").startsWith("Compra")).map(r -> r.values().get("EstadoPago")).distinct()).containsExactly("PENDING");
        // Export is read-only: derived states are unchanged afterwards.
        for (ExpenseResponse r : all(f, ExpenseStatus.ACTIVE, null)) {
            if (r.expenseType().equals("INSTALLMENT")) {
                assertThat(r.financialState()).isEqualTo(expected.get(r.id()).name());
            }
        }
    }

    private List<ExpenseResponse> list(Fixture f, ExpenseStatus status, Boolean includeCancelled, List<InstallmentFinancialState> states, int page, int size) {
        return listPaged(f, status, includeCancelled, states, page, size).content();
    }

    private com.easyfinance.expenses.application.response.PageResponse<ExpenseResponse> listPaged(Fixture f, ExpenseStatus status, Boolean includeCancelled, List<InstallmentFinancialState> states, int page, int size) {
        return listExpensesPort.listExpenses(new ListExpensesQuery(f.accountId(), null, null, null, null, null, null, status, null, null, null, states, includeCancelled, new PageQuery(page, size), null));
    }

    private Set<Long> expectedIds(Map<Long, Case> cases, java.util.function.Predicate<Case> filter) {
        return cases.entrySet().stream().filter(e -> filter.test(e.getValue())).map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    private Set<Long> ids(List<ExpenseResponse> responses) {
        return responses.stream().map(ExpenseResponse::id).collect(Collectors.toSet());
    }

    @Test
    void statusIncludeCancelledAndFinancialStateAreIndependentFilters() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Map<Long, Case> cases = seedCases(f);
        for (var states : List.of(
                List.of(InstallmentFinancialState.NO_ACTIVE_OBLIGATION),
                List.of(InstallmentFinancialState.REQUIRES_REVIEW),
                List.of(InstallmentFinancialState.SETTLED, InstallmentFinancialState.NO_ACTIVE_OBLIGATION),
                List.of(InstallmentFinancialState.PENDING, InstallmentFinancialState.SETTLED),
                List.of(InstallmentFinancialState.values()))) {
            java.util.function.Predicate<Case> inStates = c -> states.contains(c.expected());
            Set<Long> active = expectedIds(cases, c -> inStates.test(c) && c.expenseStatus().equals("ACTIVE"));
            Set<Long> cancelledSet = expectedIds(cases, c -> inStates.test(c) && c.expenseStatus().equals("CANCELLED"));
            Set<Long> both = expectedIds(cases, inStates);
            // historico: sin includeCancelled y sin status = ACTIVE; includeCancelled=false identico
            assertThat(ids(list(f, null, null, states, 0, 100))).as("default " + states).isEqualTo(active);
            assertThat(ids(list(f, null, false, states, 0, 100))).isEqualTo(active);
            // status explicito manda sobre includeCancelled
            assertThat(ids(list(f, ExpenseStatus.ACTIVE, true, states, 0, 100))).isEqualTo(active);
            assertThat(ids(list(f, ExpenseStatus.CANCELLED, true, states, 0, 100))).isEqualTo(cancelledSet);
            assertThat(ids(list(f, ExpenseStatus.CANCELLED, null, states, 0, 100))).isEqualTo(cancelledSet);
            // includeCancelled=true sin status = ambos estados del registro
            assertThat(ids(list(f, null, true, states, 0, 100))).as("both " + states).isEqualTo(both);
        }
        // sin financialState: includeCancelled=true agrega los cancelados (incluye SIMPLE cancelado); sin el parametro, historico
        long activeAll = listPaged(f, null, null, null, 0, 100).totalElements();
        long bothAll = listPaged(f, null, true, null, 0, 100).totalElements();
        long cancelledAll = listPaged(f, ExpenseStatus.CANCELLED, null, null, 0, 100).totalElements();
        assertThat(bothAll).isEqualTo(activeAll + cancelledAll);
        assertThat(cancelledAll).isPositive();
    }

    @Test
    void specificCancelledAndActiveCombinationsMatchTheRules() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Map<Long, Case> cases = seedCases(f);
        // NO_ACTIVE_OBLIGATION con gasto ACTIVE (deuda cancelada) y con gasto CANCELLED
        var noObligationBoth = list(f, null, true, List.of(InstallmentFinancialState.NO_ACTIVE_OBLIGATION), 0, 100);
        assertThat(noObligationBoth).extracting(ExpenseResponse::status).contains("ACTIVE", "CANCELLED");
        assertThat(noObligationBoth).allMatch(r -> r.installmentDebt().debtState().equals("CANCELLED"));
        // D: saldo historico, tal cual esta almacenado; no se inventa ni se modifica
        var cancelledWithCapital = noObligationBoth.stream().filter(r -> r.description().contains("deuda cancelada con capital amortizado")).findFirst().orElseThrow();
        assertThat(cancelledWithCapital.installmentDebt().pendingCapital()).isEqualByComparingTo("600");
        assertThat(cancelledWithCapital.installmentDebt().amortizedCapital()).isEqualByComparingTo("400");
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", BigDecimal.class, cancelledWithCapital.installmentDebt().debtId())).isEqualByComparingTo("600");
        // REQUIRES_REVIEW con gasto cancelado y deuda activa solo aparece con CANCELLED o includeCancelled
        String label = "Compra gasto cancelado con deuda activa";
        assertThat(list(f, null, null, List.of(InstallmentFinancialState.REQUIRES_REVIEW), 0, 100)).noneMatch(r -> r.description().equals(label));
        assertThat(list(f, ExpenseStatus.CANCELLED, null, List.of(InstallmentFinancialState.REQUIRES_REVIEW), 0, 100)).anyMatch(r -> r.description().equals(label));
        assertThat(list(f, null, true, List.of(InstallmentFinancialState.REQUIRES_REVIEW), 0, 100)).anyMatch(r -> r.description().equals(label));
        // SETTLED + NO_ACTIVE_OBLIGATION simultaneos: OR entre estados, no aparecen otros
        var union = list(f, null, true, List.of(InstallmentFinancialState.SETTLED, InstallmentFinancialState.NO_ACTIVE_OBLIGATION), 0, 100);
        assertThat(union).extracting(ExpenseResponse::financialState).containsOnly("SETTLED", "NO_ACTIVE_OBLIGATION").contains("SETTLED", "NO_ACTIVE_OBLIGATION");
        // AND con el resto de filtros: participante
        var byParticipant = listExpensesPort.listExpenses(new ListExpensesQuery(f.accountId(), null, null, null, null, f.otherParticipantId(), null, null, null, null, null,
                List.of(InstallmentFinancialState.SETTLED, InstallmentFinancialState.NO_ACTIVE_OBLIGATION), true, new PageQuery(0, 100), null)).content();
        assertThat(byParticipant).allMatch(r -> r.participantId().equals(f.otherParticipantId()));
        assertThat(ids(byParticipant)).isSubsetOf(ids(union));
        assertThat(cases).isNotEmpty();
    }

    @Test
    void paginationWithSeveralStatesAndIncludeCancelledHasConsistentTotals() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Map<Long, Case> cases = seedCases(f);
        var states = List.of(InstallmentFinancialState.PENDING, InstallmentFinancialState.SETTLED, InstallmentFinancialState.NO_ACTIVE_OBLIGATION);
        long expected = expectedIds(cases, c -> states.contains(c.expected())).size();
        var first = listPaged(f, null, true, states, 0, 3);
        assertThat(first.totalElements()).isEqualTo(expected);
        assertThat(first.totalPages()).isEqualTo((int) Math.ceil(expected / 3.0));
        java.util.List<Long> collected = new ArrayList<>();
        for (int p = 0; p < first.totalPages(); p++) {
            var page = listPaged(f, null, true, states, p, 3);
            assertThat(page.content().size()).isLessThanOrEqualTo(3);
            collected.addAll(page.content().stream().map(ExpenseResponse::id).toList());
        }
        assertThat(collected).hasSize((int) expected).doesNotHaveDuplicates();
    }

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        TestCurrentUserProvider testCurrentUserProvider() {
            return new TestCurrentUserProvider();
        }
    }

    static class TestCurrentUserProvider implements CurrentUserProvider {
        private final AtomicReference<Long> participantId = new AtomicReference<>();

        void set(Long id) {
            participantId.set(id);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            return Optional.of(new CurrentUser(1L, participantId.get(), "ef04@example.com", Set.of("USER"), true));
        }
    }
}
