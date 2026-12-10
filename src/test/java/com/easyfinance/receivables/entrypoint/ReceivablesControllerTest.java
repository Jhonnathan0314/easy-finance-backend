package com.easyfinance.receivables.entrypoint;

import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.application.port.in.ReceivablePorts.*;
import com.easyfinance.receivables.application.response.ReceivableResponses.*;
import com.easyfinance.receivables.domain.*;
import com.easyfinance.receivables.entrypoint.rest.ReceivablesController;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReceivablesControllerTest {

    private final CounterpartiesPort counterparties = mock(CounterpartiesPort.class);
    private final ReceivablesPort receivables = mock(ReceivablesPort.class);
    private final ReceivableMovementsPort movements = mock(ReceivableMovementsPort.class);
    private final ReceivableTermsPort terms = mock(ReceivableTermsPort.class);
    private final ReceivableSummaryPort summary = mock(ReceivableSummaryPort.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new ReceivablesController(counterparties, receivables, movements, terms, summary))
                .setControllerAdvice(new GlobalExceptionHandler()).setValidator(validator).build();
    }

    private static ReceivableView view() {
        AmountsView amounts = new AmountsView(null, new BigDecimal("100.00"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("100.00"), null);
        return new ReceivableView(7L, 3L, "Ana", 1L, "R", null, null, ReceivableState.ACTIVE, amounts, new PartialDateView(null, DatePrecision.UNKNOWN), 1, null, null,
                null, null, Instant.now(), Instant.now(), Instant.now());
    }

    private static final String CREATE = """
            {"idempotencyKey":"key-12345678","counterpartyId":3,"ownerParticipantId":1,"name":"Préstamo","originatedPrecision":"UNKNOWN",
             "origin":{"type":"OPENING_BALANCE","capitalAmount":100.00,"datePrecision":"UNKNOWN"}}""";

    @Test
    void createReturns201AndMapsTheCommand() throws Exception {
        when(receivables.create(any())).thenReturn(new ReceivableResult(view(), false));
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.receivable.id").value(7)).andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.receivable.amounts.outstandingPrincipal").value(100.0));
        ArgumentCaptor<CreateReceivable> captor = ArgumentCaptor.forClass(CreateReceivable.class);
        verify(receivables).create(captor.capture());
        assertThat(captor.getValue().accountId()).isEqualTo(9L);                                  // account comes from the path
        assertThat(captor.getValue().origin().type()).isEqualTo(MovementType.OPENING_BALANCE);
        assertThat(captor.getValue().idempotencyKey()).isEqualTo("key-12345678");
    }

    @Test
    void replayReturns200() throws Exception {
        when(receivables.create(any())).thenReturn(new ReceivableResult(view(), true));
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true));
    }

    @Test
    void bodyAccountIdIsIgnoredAndIdempotencyKeyIsMandatory() throws Exception {
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("\"idempotencyKey\":\"key-12345678\",", ""))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("key-12345678", "short"))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("key-12345678", "x".repeat(101)))).andExpect(status().isBadRequest());
        verifyNoInteractions(receivables);
    }

    @Test
    void shapeValidation() throws Exception {
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("100.00", "100.005"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("100.00", "10000000000000.00"))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("\"originatedPrecision\":\"UNKNOWN\",", ""))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("OPENING_BALANCE", "BONUS"))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_JSON"));
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_JSON"));
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON)
                .content(CREATE.replace("\"name\":\"Préstamo\"", "\"name\":\"" + "n".repeat(151) + "\""))).andExpect(status().isBadRequest());
        verifyNoInteractions(receivables);
    }

    @Test
    void businessErrorsMapToHttpStatuses() throws Exception {
        org.mockito.Mockito.doThrow(new BusinessRuleViolationException("COUNTERPARTY_INACTIVE", "inactive")).when(receivables).create(any());
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("COUNTERPARTY_INACTIVE"));
        org.mockito.Mockito.doThrow(new ConflictException("IDEMPOTENCY_KEY_CONFLICT", "conflict")).when(receivables).create(any());
        mvc.perform(post("/api/v1/accounts/9/receivables").contentType(MediaType.APPLICATION_JSON).content(CREATE))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_CONFLICT"));
        when(receivables.get(9L, 99L)).thenThrow(new NotFoundException("RECEIVABLE_NOT_FOUND", "nope"));
        mvc.perform(get("/api/v1/accounts/9/receivables/99")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RECEIVABLE_NOT_FOUND"));
    }

    @Test
    void registerMovementAndPreviewRoutes() throws Exception {
        String body = """
                {"idempotencyKey":"key-12345678","previewHash":"abc","movement":{"type":"COLLECTION","capitalAmount":10.00,"interestAmount":1.50,"date":"2025-03-01",
                 "datePrecision":"EXACT","cashEffect":"CASH_INFLOW","paymentMethodId":4,"participantId":1}}""";
        when(movements.register(any())).thenReturn(new MovementResult(null, null, view(), List.of("CHRONOLOGY_INCONCLUSIVE"), false));
        mvc.perform(post("/api/v1/accounts/9/receivables/7/movements").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.warnings[0]").value("CHRONOLOGY_INCONCLUSIVE"));
        ArgumentCaptor<RegisterMovement> captor = ArgumentCaptor.forClass(RegisterMovement.class);
        verify(movements).register(captor.capture());
        assertThat(captor.getValue().spec().capitalAmount()).isEqualByComparingTo("10.00");
        assertThat(captor.getValue().spec().interestAmount()).isEqualByComparingTo("1.50");
        assertThat(captor.getValue().spec().cashEffect()).isEqualTo(CashEffect.CASH_INFLOW);
        assertThat(captor.getValue().previewHash()).isEqualTo("abc");
        assertThat(captor.getValue().receivableId()).isEqualTo(7L);

        when(movements.preview(any())).thenReturn(new PreviewResult(true, new BigDecimal("90.00"), ReceivableState.ACTIVE, List.of(), null, "h", 1, Instant.now()));
        String previewBody = body.replace("\"idempotencyKey\":\"key-12345678\",\"previewHash\":\"abc\",", "");
        mvc.perform(post("/api/v1/accounts/9/receivables/7/movements/preview").contentType(MediaType.APPLICATION_JSON).content(previewBody))
                .andExpect(status().isOk()).andExpect(jsonPath("$.previewHash").value("h"));
        mvc.perform(post("/api/v1/accounts/9/receivables/7/movements/5/replace/preview").contentType(MediaType.APPLICATION_JSON)
                .content(previewBody.replace("\"movement\"", "\"reason\":\"Corrección de monto\",\"movement\""))).andExpect(status().isOk());
        ArgumentCaptor<PreviewMovement> preview = ArgumentCaptor.forClass(PreviewMovement.class);
        verify(movements, org.mockito.Mockito.times(2)).preview(preview.capture());
        assertThat(preview.getAllValues().get(0).targetMovementId()).isNull();
        assertThat(preview.getAllValues().get(1).targetMovementId()).isEqualTo(5L);
        assertThat(preview.getAllValues().get(1).reason()).isEqualTo("Corrección de monto");
    }

    @Test
    void cancelAndReplaceRequireKeyAndReason() throws Exception {
        mvc.perform(post("/api/v1/accounts/9/receivables/7/movements/5/cancel").contentType(MediaType.APPLICATION_JSON).content("{\"idempotencyKey\":\"key-12345678\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/accounts/9/receivables/7/cancel").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Ya no aplica\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/accounts/9/receivables/7/movements/5/replace").contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\":\"key-12345678\",\"movement\":{\"type\":\"COLLECTION\",\"datePrecision\":\"UNKNOWN\"}}")).andExpect(status().isBadRequest());
        verifyNoInteractions(movements);
        verify(receivables, never()).cancel(any());
    }

    @Test
    void summaryRouteIsNotShadowedByTheIdRouteAndParsesDates() throws Exception {
        when(summary.summary(any(), any(), any())).thenReturn(new SummaryResponse(null, null));
        mvc.perform(get("/api/v1/accounts/9/receivables/summary").param("from", "2025-01-01").param("to", "2025-12-31")).andExpect(status().isOk());
        verify(summary).summary(9L, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31));
        mvc.perform(get("/api/v1/accounts/9/receivables/summary").param("from", "01/01/2025")).andExpect(status().isBadRequest());
    }

    @Test
    void patchMapsOnlyProvidedFields() throws Exception {
        when(receivables.update(any())).thenReturn(view());
        mvc.perform(patch("/api/v1/accounts/9/receivables/7").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Nuevo\",\"clearReportedOriginalPrincipal\":true}")).andExpect(status().isOk());
        ArgumentCaptor<UpdateReceivable> captor = ArgumentCaptor.forClass(UpdateReceivable.class);
        verify(receivables).update(captor.capture());
        assertThat(captor.getValue().name()).isEqualTo("Nuevo");
        assertThat(captor.getValue().description()).isNull();
        assertThat(captor.getValue().clearReportedOriginalPrincipal()).isTrue();
    }

    @Test
    void counterpartyAndTermsRoutes() throws Exception {
        when(counterparties.create(any())).thenReturn(new CounterpartyResult(new CounterpartyView(3L, "Ana", CounterpartyRelationship.FAMILY, null, CounterpartyStatus.ACTIVE, Instant.now(), Instant.now()), false));
        mvc.perform(post("/api/v1/accounts/9/counterparties").contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\":\"key-12345678\",\"name\":\"Ana\",\"relationship\":\"FAMILY\"}")).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/accounts/9/counterparties").contentType(MediaType.APPLICATION_JSON).content("{\"idempotencyKey\":\"key-12345678\",\"name\":\"  \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/accounts/9/counterparties/3/deactivate").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        when(terms.register(any())).thenReturn(new TermsResult(null, null, false));
        mvc.perform(post("/api/v1/accounts/9/receivables/7/terms").contentType(MediaType.APPLICATION_JSON).content("""
                {"idempotencyKey":"key-12345678","terms":{"scope":"AMENDMENT","scheduleKind":"UNSPECIFIED","interestPolicy":"STATED_RATE","statedPeriodicRate":0.020000,
                 "effectivePrecision":"UNKNOWN","reason":"Acordado"}}""")).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/accounts/9/receivables/7/terms").contentType(MediaType.APPLICATION_JSON).content("""
                {"idempotencyKey":"key-12345678","terms":{"scope":"AMENDMENT","scheduleKind":"UNSPECIFIED","interestPolicy":"STATED_RATE","statedPeriodicRate":0.0200001,
                 "effectivePrecision":"UNKNOWN","reason":"Acordado"}}""")).andExpect(status().isBadRequest());
    }
}
