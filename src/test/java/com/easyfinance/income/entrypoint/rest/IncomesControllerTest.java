package com.easyfinance.income.entrypoint.rest;

import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.command.UpdateIncomeCommand;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.port.in.DuplicateIncomePort;
import com.easyfinance.income.application.port.in.GetIncomePort;
import com.easyfinance.income.application.port.in.ListIncomesPort;
import com.easyfinance.income.application.port.in.UpdateIncomePort;
import com.easyfinance.income.application.query.ListIncomesQuery;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.income.application.response.PageResponse;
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

class IncomesControllerTest {

    private final CreateIncomePort createIncomePort = mock(CreateIncomePort.class);
    private final ListIncomesPort listIncomesPort = mock(ListIncomesPort.class);
    private final GetIncomePort getIncomePort = mock(GetIncomePort.class);
    private final UpdateIncomePort updateIncomePort = mock(UpdateIncomePort.class);
    private final CancelIncomePort cancelIncomePort = mock(CancelIncomePort.class);
    private final DuplicateIncomePort duplicateIncomePort = mock(DuplicateIncomePort.class);
    private final com.easyfinance.income.application.port.in.AssignIncomePeriodPort assignPeriodPort = mock(com.easyfinance.income.application.port.in.AssignIncomePeriodPort.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders
                .standaloneSetup(new IncomesController(createIncomePort, listIncomesPort, getIncomePort, updateIncomePort, cancelIncomePort, duplicateIncomePort, assignPeriodPort))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void incomeEndpointsDelegate() throws Exception {
        when(createIncomePort.createIncome(any())).thenReturn(income());
        when(listIncomesPort.listIncomes(any())).thenReturn(new PageResponse<>(List.of(income()), 0, 20, 1, 1));
        when(getIncomePort.getIncome(1L, 5L)).thenReturn(income());
        when(updateIncomePort.updateIncome(any())).thenReturn(income());
        when(duplicateIncomePort.duplicateIncome(any())).thenReturn(income());

        mockMvc.perform(post("/api/v1/accounts/1/incomes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"description":"Salary","amount":2500000,"incomeDate":"2026-05-10"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(get("/api/v1/accounts/1/incomes?year=2026&from=2026-05-01&to=2026-05-31&status=ACTIVE&sort=incomeDate,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].description").value("Salary"));

        mockMvc.perform(get("/api/v1/accounts/1/incomes/5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(2500000.00));

        mockMvc.perform(put("/api/v1/accounts/1/incomes/5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"description":"Updated salary","amount":2600000,"incomeDate":"2026-05-11"}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/accounts/1/incomes/5/cancel"))
                .andExpect(status().isNoContent());
        verify(cancelIncomePort).cancelIncome(1L, 5L);

        mockMvc.perform(post("/api/v1/accounts/1/incomes/5/duplicate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"incomeDate":"2026-06-30","amount":5200000,"description":"June salary"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void validatesCreateRequest() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/incomes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"description":"","amount":0,"incomeDate":"2026-05-10"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void createAndUpdateAcceptOptionalParticipantId() throws Exception {
        when(createIncomePort.createIncome(any())).thenReturn(income());
        when(updateIncomePort.updateIncome(any())).thenReturn(income());

        mockMvc.perform(post("/api/v1/accounts/1/incomes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"participantId":20,"description":"Salary","amount":2500000,"incomeDate":"2026-05-10"}
                                """))
                .andExpect(status().isCreated());

        ArgumentCaptor<CreateIncomeCommand> createCaptor = ArgumentCaptor.forClass(CreateIncomeCommand.class);
        verify(createIncomePort).createIncome(createCaptor.capture());
        assertThat(createCaptor.getValue().participantId()).isEqualTo(20L);

        mockMvc.perform(put("/api/v1/accounts/1/incomes/5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"categoryId":2,"participantId":30,"description":"Updated salary","amount":2600000,"incomeDate":"2026-05-11"}
                                """))
                .andExpect(status().isOk());

        ArgumentCaptor<UpdateIncomeCommand> updateCaptor = ArgumentCaptor.forClass(UpdateIncomeCommand.class);
        verify(updateIncomePort).updateIncome(updateCaptor.capture());
        assertThat(updateCaptor.getValue().participantId()).isEqualTo(30L);
    }

    @Test
    void validatesDuplicateRequest() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/incomes/5/duplicate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount":0}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void listReceivesTrimmedSearchParam() throws Exception {
        when(listIncomesPort.listIncomes(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/incomes?search= Nomina "))
                .andExpect(status().isOk());

        ArgumentCaptor<ListIncomesQuery> captor = ArgumentCaptor.forClass(ListIncomesQuery.class);
        verify(listIncomesPort).listIncomes(captor.capture());
        assertThat(captor.getValue().search()).isEqualTo("Nomina");
    }

    @Test
    void listIgnoresBlankSearchParam() throws Exception {
        when(listIncomesPort.listIncomes(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/incomes?search=   "))
                .andExpect(status().isOk());

        ArgumentCaptor<ListIncomesQuery> captor = ArgumentCaptor.forClass(ListIncomesQuery.class);
        verify(listIncomesPort).listIncomes(captor.capture());
        assertThat(captor.getValue().search()).isNull();
    }

    @Test
    void listReceivesYearAndMonthParams() throws Exception {
        when(listIncomesPort.listIncomes(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/incomes?year=2026&month=5"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListIncomesQuery> captor = ArgumentCaptor.forClass(ListIncomesQuery.class);
        verify(listIncomesPort).listIncomes(captor.capture());
        assertThat(captor.getValue().year()).isEqualTo(2026);
        assertThat(captor.getValue().month()).isEqualTo(5);
    }

    @Test
    void listReceivesMultipleCategoryIds() throws Exception {
        when(listIncomesPort.listIncomes(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/incomes?categoryIds=2&categoryIds=4"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListIncomesQuery> captor = ArgumentCaptor.forClass(ListIncomesQuery.class);
        verify(listIncomesPort).listIncomes(captor.capture());
        assertThat(captor.getValue().categoryIds()).containsExactly(2L, 4L);
    }

    @Test
    void listOmitsCategoryIdsByDefault() throws Exception {
        when(listIncomesPort.listIncomes(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/accounts/1/incomes"))
                .andExpect(status().isOk());

        ArgumentCaptor<ListIncomesQuery> captor = ArgumentCaptor.forClass(ListIncomesQuery.class);
        verify(listIncomesPort).listIncomes(captor.capture());
        assertThat(captor.getValue().categoryIds()).isNull();
    }

    private static IncomeResponse income() {
        return new IncomeResponse(
                5L,
                1L,
                2L,
                10L,
                "Salary",
                new BigDecimal("2500000.00"),
                "COP",
                LocalDate.of(2026, 5, 10),
                "ACTIVE",
                Instant.now(),
                Instant.now()
        );
    }

    @Test
    void patchPeriodAssignsAndClearsThroughTheSamePort() throws Exception {
        when(assignPeriodPort.assignPeriod(any())).thenReturn(income());

        mockMvc.perform(patch("/api/v1/accounts/1/incomes/5/period")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"financialPeriod\":{\"mode\":\"EXPLICIT\",\"year\":2027,\"month\":1}}"))
                .andExpect(status().isOk());
        org.mockito.ArgumentCaptor<com.easyfinance.income.application.command.AssignIncomePeriodCommand> captor =
                org.mockito.ArgumentCaptor.forClass(com.easyfinance.income.application.command.AssignIncomePeriodCommand.class);
        verify(assignPeriodPort).assignPeriod(captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals(java.time.YearMonth.of(2027, 1), captor.getValue().financialPeriod().stored());

        mockMvc.perform(patch("/api/v1/accounts/1/incomes/5/period")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"financialPeriod\":{\"mode\":\"AUTO\"}}"))
                .andExpect(status().isOk());
        verify(assignPeriodPort, org.mockito.Mockito.times(2)).assignPeriod(captor.capture());
        org.junit.jupiter.api.Assertions.assertNull(captor.getValue().financialPeriod().stored());
    }

    @Test
    void invalidPeriodsAreRejectedBeforeReachingTheUseCase() throws Exception {
        for (String body : List.of(
                "{\"financialPeriod\":{\"mode\":\"EXPLICIT\",\"year\":2027}}",
                "{\"financialPeriod\":{\"mode\":\"EXPLICIT\",\"year\":2027,\"month\":13}}",
                "{\"financialPeriod\":{\"mode\":\"EXPLICIT\",\"year\":1999,\"month\":1}}",
                "{\"financialPeriod\":{\"mode\":\"AUTO\",\"year\":2027,\"month\":1}}",
                "{\"financialPeriod\":{\"mode\":\"MAYBE\"}}")) {
            mockMvc.perform(patch("/api/v1/accounts/1/incomes/5/period").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("INCOME_PERIOD_INVALID"));
        }
        mockMvc.perform(patch("/api/v1/accounts/1/incomes/5/period").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(assignPeriodPort);
    }

    @Test
    void bulkAssignmentDelegatesAndReturnsTheSummary() throws Exception {
        when(assignPeriodPort.assignPeriods(any())).thenReturn(new com.easyfinance.income.application.response.IncomePeriodAssignmentResponse(2, new java.math.BigDecimal("300.50"),
                List.of(new com.easyfinance.income.application.response.IncomePeriodAssignmentResponse.ByPeriod(2027, 1, 2, new java.math.BigDecimal("300.50")))));

        mockMvc.perform(post("/api/v1/accounts/1/incomes/period-assignments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"incomeIds\":[5,6],\"financialPeriod\":{\"mode\":\"EXPLICIT\",\"year\":2027,\"month\":1}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value(2))
                .andExpect(jsonPath("$.totalAmount").value(300.50))
                .andExpect(jsonPath("$.byPeriod[0].month").value(1));
    }

    @Test
    void createAndUpdateAcceptAnOptionalFinancialPeriodAndListAcceptsTheBasis() throws Exception {
        when(createIncomePort.createIncome(any())).thenReturn(income());
        when(updateIncomePort.updateIncome(any())).thenReturn(income());
        when(listIncomesPort.listIncomes(any())).thenReturn(new PageResponse<>(List.of(income()), 0, 20, 1, 1));

        mockMvc.perform(post("/api/v1/accounts/1/incomes").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":2,\"description\":\"Salary\",\"amount\":2500000,\"incomeDate\":\"2026-12-14\",\"financialPeriod\":{\"mode\":\"EXPLICIT\",\"year\":2027,\"month\":1}}"))
                .andExpect(status().isCreated());
        org.mockito.ArgumentCaptor<com.easyfinance.income.application.command.CreateIncomeCommand> create = org.mockito.ArgumentCaptor.forClass(com.easyfinance.income.application.command.CreateIncomeCommand.class);
        verify(createIncomePort).createIncome(create.capture());
        org.junit.jupiter.api.Assertions.assertEquals(java.time.YearMonth.of(2027, 1), create.getValue().financialPeriod().stored());
        org.junit.jupiter.api.Assertions.assertEquals(java.time.LocalDate.of(2026, 12, 14), create.getValue().incomeDate());

        mockMvc.perform(put("/api/v1/accounts/1/incomes/5").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":2,\"description\":\"Salary\",\"amount\":2500000,\"incomeDate\":\"2026-12-14\"}"))
                .andExpect(status().isOk());
        org.mockito.ArgumentCaptor<com.easyfinance.income.application.command.UpdateIncomeCommand> update = org.mockito.ArgumentCaptor.forClass(com.easyfinance.income.application.command.UpdateIncomeCommand.class);
        verify(updateIncomePort).updateIncome(update.capture());
        org.junit.jupiter.api.Assertions.assertNull(update.getValue().financialPeriod(), "absent means unchanged");

        mockMvc.perform(get("/api/v1/accounts/1/incomes").param("year", "2027").param("month", "1").param("basis", "RECEIVED")).andExpect(status().isOk());
        org.mockito.ArgumentCaptor<com.easyfinance.income.application.query.ListIncomesQuery> list = org.mockito.ArgumentCaptor.forClass(com.easyfinance.income.application.query.ListIncomesQuery.class);
        verify(listIncomesPort).listIncomes(list.capture());
        org.junit.jupiter.api.Assertions.assertEquals(com.easyfinance.income.application.query.IncomeBasis.RECEIVED, list.getValue().basis());
        mockMvc.perform(get("/api/v1/accounts/1/incomes").param("basis", "NOPE")).andExpect(status().isBadRequest());
    }
}
