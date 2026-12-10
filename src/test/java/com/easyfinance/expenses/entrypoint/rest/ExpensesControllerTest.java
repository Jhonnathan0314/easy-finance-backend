package com.easyfinance.expenses.entrypoint.rest;

import com.easyfinance.expenses.application.command.CreateExpenseCommand;
import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.command.UpdateExpenseCommand;
import com.easyfinance.expenses.application.port.in.CancelExpensePort;
import com.easyfinance.expenses.application.port.in.CreateExpensePort;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.expenses.application.port.in.DuplicateExpensePort;
import com.easyfinance.expenses.application.port.in.GetExpensePort;
import com.easyfinance.expenses.application.port.in.ListExpensesPort;
import com.easyfinance.expenses.application.port.in.UpdateExpensePort;
import com.easyfinance.expenses.application.query.ListExpensesQuery;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.application.response.PageResponse;
import com.easyfinance.expenses.domain.model.ExpenseType;
import com.easyfinance.shared.infrastructure.error.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ExpensesControllerTest {

    private final CreateExpensePort createExpensePort = mock(CreateExpensePort.class);
    private final CreateInstallmentExpensePort createInstallmentExpensePort = mock(CreateInstallmentExpensePort.class);
    private final ListExpensesPort listExpensesPort = mock(ListExpensesPort.class);
    private final GetExpensePort getExpensePort = mock(GetExpensePort.class);
    private final UpdateExpensePort updateExpensePort = mock(UpdateExpensePort.class);
    private final CancelExpensePort cancelExpensePort = mock(CancelExpensePort.class);
    private final DuplicateExpensePort duplicateExpensePort = mock(DuplicateExpensePort.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ExpensesController(createExpensePort, createInstallmentExpensePort, listExpensesPort, getExpensePort, updateExpensePort, cancelExpensePort, duplicateExpensePort))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void expenseCrudEndpointsDelegate() throws Exception {
        when(createExpensePort.createExpense(any())).thenReturn(expense());
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(expense()), 0, 20, 1, 1));
        when(getExpensePort.getExpense(1L, 5L)).thenReturn(expense());
        when(updateExpensePort.updateExpense(any())).thenReturn(expense());
        when(duplicateExpensePort.duplicateExpense(any())).thenReturn(expense());

        mockMvc.perform(post("/api/v1/accounts/1/expenses")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"paymentMethodId":3,"description":"Lunch","amount":12000,"expenseDate":"2026-05-09","paymentState":"PAID"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.expenseType").value("SIMPLE"));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?from=2026-05-01&to=2026-05-31&paymentState=PAID"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].description").value("Lunch"));

        mockMvc.perform(get("/api/v1/accounts/1/expenses/5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(put("/api/v1/accounts/1/expenses/5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"paymentMethodId":3,"description":"Dinner","amount":15000,"expenseDate":"2026-05-09","paymentState":"PAID"}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/accounts/1/expenses/5/cancel"))
                .andExpect(status().isNoContent());
        verify(cancelExpensePort).cancelExpense(1L, 5L);

        mockMvc.perform(post("/api/v1/accounts/1/expenses/5/duplicate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expenseDate":"2026-06-15","amount":85000,"description":"Mercado junio","paymentState":"PAID"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.expenseType").value("SIMPLE"));
    }

    @Test
    void validatesCreateRequest() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/expenses")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"paymentMethodId":3,"description":"","amount":0,"expenseDate":"2026-05-09"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void createInstallmentAndUpdateAcceptOptionalParticipantId() throws Exception {
        when(createExpensePort.createExpense(any())).thenReturn(expense());
        when(createInstallmentExpensePort.createInstallmentExpense(any())).thenReturn(installmentExpense());
        when(updateExpensePort.updateExpense(any())).thenReturn(expense());

        mockMvc.perform(post("/api/v1/accounts/1/expenses")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"participantId":20,"paymentMethodId":3,"description":"Lunch","amount":12000,"expenseDate":"2026-05-09","paymentState":"PAID"}
                                """))
                .andExpect(status().isCreated());

        ArgumentCaptor<CreateExpenseCommand> createCaptor = ArgumentCaptor.forClass(CreateExpenseCommand.class);
        verify(createExpensePort).createExpense(createCaptor.capture());
        assertThat(createCaptor.getValue().participantId()).isEqualTo(20L);

        mockMvc.perform(post("/api/v1/accounts/1/expenses/installments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"participantId":21,"paymentMethodId":3,"description":"Laptop","totalAmount":1200000,"expenseDate":"2026-05-11","installmentCount":6,"installmentAmount":200000,"firstInstallmentDate":"2026-06-01","debtName":"Laptop debt","notes":"No payments"}
                                """))
                .andExpect(status().isCreated());

        ArgumentCaptor<CreateInstallmentExpenseCommand> installmentCaptor = ArgumentCaptor.forClass(CreateInstallmentExpenseCommand.class);
        verify(createInstallmentExpensePort).createInstallmentExpense(installmentCaptor.capture());
        assertThat(installmentCaptor.getValue().participantId()).isEqualTo(21L);

        mockMvc.perform(put("/api/v1/accounts/1/expenses/5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"participantId":30,"paymentMethodId":3,"description":"Dinner","amount":15000,"expenseDate":"2026-05-09","paymentState":"PAID"}
                                """))
                .andExpect(status().isOk());

        ArgumentCaptor<UpdateExpenseCommand> updateCaptor = ArgumentCaptor.forClass(UpdateExpenseCommand.class);
        verify(updateExpensePort).updateExpense(updateCaptor.capture());
        assertThat(updateCaptor.getValue().participantId()).isEqualTo(30L);
    }

    @Test
    void validatesDuplicateRequest() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/expenses/5/duplicate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":0}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void listReceivesTrimmedSearchParam() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?search= Mercado "))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().search()).isEqualTo("Mercado");
    }

    @Test
    void listIgnoresBlankSearchParam() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?search=   "))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().search()).isNull();
    }

    @Test
    void listReceivesExpenseTypeParam() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?expenseType=INSTALLMENT"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().expenseType()).isEqualTo(ExpenseType.INSTALLMENT);
    }

    @Test
    void listReceivesDebtPaymentOriginTrueParam() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?debtPaymentOrigin=true"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().debtPaymentOrigin()).isTrue();
    }

    @Test
    void listReceivesDebtPaymentOriginFalseParam() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?debtPaymentOrigin=false"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().debtPaymentOrigin()).isFalse();
    }

    @Test
    void listOmitsDebtPaymentOriginByDefault() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().debtPaymentOrigin()).isNull();
    }

    @Test
    void listReceivesMultipleCategoryAndPaymentMethodIds() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?categoryIds=2&categoryIds=4&paymentMethodIds=3&paymentMethodIds=7"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().categoryIds()).containsExactly(2L, 4L);
        assertThat(captor.getValue().paymentMethodIds()).containsExactly(3L, 7L);
    }

    @Test
    void listOmitsCategoryAndPaymentMethodIdsByDefault() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().categoryIds()).isNull();
        assertThat(captor.getValue().paymentMethodIds()).isNull();
    }

    @Test
    void listPassesFinancialStateFilterAndExposesDerivedStateWithoutTouchingPaymentState() throws Exception {
        var summary = new com.easyfinance.expenses.application.response.InstallmentDebtSummaryResponse(
                9L, "ACTIVE", new BigDecimal("1200000.00"), new BigDecimal("600000.00"), new BigDecimal("600000.00"), new BigDecimal("15000.00"), true);
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(
                List.of(installmentExpense().withInstallmentFinancialState("PARTIALLY_PAID", summary), expense()), 0, 20, 2, 1));

        mockMvc.perform(get("/api/v1/accounts/1/expenses?financialState=PARTIALLY_PAID&financialState=PENDING&paymentState=PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].paymentState").value("PENDING"))
                .andExpect(jsonPath("$.content[0].financialState").value("PARTIALLY_PAID"))
                .andExpect(jsonPath("$.content[0].installmentDebt.debtId").value(9))
                .andExpect(jsonPath("$.content[0].installmentDebt.debtState").value("ACTIVE"))
                .andExpect(jsonPath("$.content[0].installmentDebt.originalCapital").value(1200000.00))
                .andExpect(jsonPath("$.content[0].installmentDebt.amortizedCapital").value(600000.00))
                .andExpect(jsonPath("$.content[0].installmentDebt.pendingCapital").value(600000.00))
                .andExpect(jsonPath("$.content[0].installmentDebt.interestPaid").value(15000.00))
                .andExpect(jsonPath("$.content[0].installmentDebt.consistent").value(true))
                .andExpect(jsonPath("$.content[1].financialState").isEmpty())
                .andExpect(jsonPath("$.content[1].installmentDebt").isEmpty());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort).listExpenses(captor.capture());
        assertThat(captor.getValue().financialStates()).containsExactly(
                com.easyfinance.expenses.domain.model.InstallmentFinancialState.PARTIALLY_PAID,
                com.easyfinance.expenses.domain.model.InstallmentFinancialState.PENDING);
        assertThat(captor.getValue().paymentState()).isEqualTo(ExpensePaymentState.PENDING);
    }

    @Test
    void listPassesIncludeCancelledAndKeepsHistoricalDefault() throws Exception {
        when(listExpensesPort.listExpenses(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/expenses")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/accounts/1/expenses?includeCancelled=true&financialState=NO_ACTIVE_OBLIGATION")).andExpect(status().isOk());

        ArgumentCaptor<ListExpensesQuery> captor = ArgumentCaptor.forClass(ListExpensesQuery.class);
        verify(listExpensesPort, org.mockito.Mockito.times(2)).listExpenses(captor.capture());
        assertThat(captor.getAllValues().get(0).includeCancelled()).isNull();
        assertThat(captor.getAllValues().get(0).status()).isNull();
        assertThat(captor.getAllValues().get(1).includeCancelled()).isTrue();
        assertThat(captor.getAllValues().get(1).status()).isNull();
    }

    @Test
    void listRejectsUnknownFinancialState() throws Exception {
        mockMvc.perform(get("/api/v1/accounts/1/expenses?financialState=PAID"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void installmentRequestIgnoresPaymentStateAndAlwaysReturnsPending() throws Exception {
        when(createInstallmentExpensePort.createInstallmentExpense(any())).thenReturn(installmentExpense());

        mockMvc.perform(post("/api/v1/accounts/1/expenses/installments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"paymentMethodId":3,"description":"Laptop","totalAmount":1200000,"expenseDate":"2026-05-11","installmentCount":6,"installmentAmount":200000,"firstInstallmentDate":"2026-06-01","paymentState":"PAID"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentState").value("PENDING"));
        // the request/command carry no paymentState: the unknown property is ignored (documented EF-04 regression)
        assertThat(java.util.Arrays.stream(com.easyfinance.expenses.entrypoint.rest.dto.CreateInstallmentExpenseRequest.class.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName)).doesNotContain("paymentState");
        assertThat(java.util.Arrays.stream(CreateInstallmentExpenseCommand.class.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName)).doesNotContain("paymentState");
    }

    @Test
    void installmentExpenseEndpointDelegates() throws Exception {
        when(createInstallmentExpensePort.createInstallmentExpense(any())).thenReturn(installmentExpense());

        mockMvc.perform(post("/api/v1/accounts/1/expenses/installments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"paymentMethodId":3,"description":"Laptop","totalAmount":1200000,"expenseDate":"2026-05-11","installmentCount":6,"installmentAmount":200000,"firstInstallmentDate":"2026-06-01","debtName":"Laptop debt","notes":"No payments"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.expenseType").value("INSTALLMENT"))
                .andExpect(jsonPath("$.paymentState").value("PENDING"));
    }

    private static ExpenseResponse expense() {
        return new ExpenseResponse(
                5L,
                1L,
                2L,
                3L,
                10L,
                "Lunch",
                new BigDecimal("12000.00"),
                "COP",
                LocalDate.of(2026, 5, 9),
                "PAID",
                "ACTIVE",
                "SIMPLE",
                Instant.now(),
                Instant.now()
        );
    }

    private static ExpenseResponse installmentExpense() {
        return new ExpenseResponse(
                6L,
                1L,
                2L,
                3L,
                10L,
                "Laptop",
                new BigDecimal("1200000.00"),
                "COP",
                LocalDate.of(2026, 5, 11),
                "PENDING",
                "ACTIVE",
                "INSTALLMENT",
                Instant.now(),
                Instant.now()
        );
    }
}
