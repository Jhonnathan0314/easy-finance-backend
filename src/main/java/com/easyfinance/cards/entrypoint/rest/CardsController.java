package com.easyfinance.cards.entrypoint.rest;

import com.easyfinance.cards.application.response.CardViews.BillingPeriodsView;
import com.easyfinance.cards.application.response.CardViews.CardSummaryView;
import com.easyfinance.cards.application.response.CardViews.CardsOverviewView;
import com.easyfinance.cards.application.response.CardViews.MovementPage;
import com.easyfinance.cards.application.response.CardViews.MovementView;
import com.easyfinance.cards.application.response.CardViews.ObligationsView;
import com.easyfinance.cards.application.response.CardViews.OpeningCompositionView;
import com.easyfinance.cards.application.response.CardViews.ReconciliationView;
import com.easyfinance.cards.application.response.CardViews.StatementComparisonView;
import com.easyfinance.cards.application.response.CardViews.StatementView;
import com.easyfinance.cards.application.response.CardViews.TermsListView;
import com.easyfinance.cards.application.response.CardViews.TermsView;
import com.easyfinance.cards.application.response.SimpleCardViews.Configuration;
import com.easyfinance.cards.application.response.SimpleCardViews.Overview;
import com.easyfinance.cards.application.usecase.SimpleCardQueryUseCase;
import com.easyfinance.cards.entrypoint.rest.dto.SimpleCardRequests.ConfigurationRequest;
import com.easyfinance.cards.application.usecase.CardMovementUseCase;
import com.easyfinance.cards.application.usecase.CardMovementUseCase.CreateMovement;
import com.easyfinance.cards.application.usecase.CardOpeningCompositionUseCase;
import com.easyfinance.cards.application.usecase.CardOpeningCompositionUseCase.SetComposition;
import com.easyfinance.cards.application.usecase.CardQueryUseCase;
import com.easyfinance.cards.application.usecase.CardReconciliationUseCase;
import com.easyfinance.cards.application.usecase.CardReconciliationUseCase.Cause;
import com.easyfinance.cards.application.usecase.CardReconciliationUseCase.Register;
import com.easyfinance.cards.application.usecase.CardStatementUseCase;
import com.easyfinance.cards.application.usecase.CardStatementUseCase.DeclareStatement;
import com.easyfinance.cards.application.usecase.CardTermsUseCase;
import com.easyfinance.cards.application.usecase.CardTermsUseCase.CreateTerms;
import com.easyfinance.cards.entrypoint.rest.dto.CardRequests.CancelRequest;
import com.easyfinance.cards.entrypoint.rest.dto.CardRequests.CreateMovementRequest;
import com.easyfinance.cards.entrypoint.rest.dto.CardRequests.CreateTermsRequest;
import com.easyfinance.cards.entrypoint.rest.dto.CardRequests.DeclareStatementRequest;
import com.easyfinance.cards.entrypoint.rest.dto.CardRequests.RegisterReconciliationRequest;
import com.easyfinance.cards.entrypoint.rest.dto.CardRequests.SetOpeningCompositionRequest;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@Tag(name = "Credit cards (EF-11)", description = """
        Facturacion y gestion de tarjetas de credito. Toda cifra lleva basis (CALCULATED | DECLARED | ESTIMATED); lo calculado y lo declarado por el banco nunca se mezclan ni se corrigen entre si. \
        paymentApplication = ESTIMATED_FIFO (los pagos se aplican al periodo facturado mas antiguo). Nunca se calculan intereses ni mora; sin condiciones declaradas no se inventan fechas (NOT_ESTIMABLE). \
        Lectura: miembros activos. Escritura: ADMIN o el titular de esa tarjeta (403 CARD_ACCOUNT_NOT_ALLOWED); cuenta archivada solo lectura. Un financial account que no es tarjeta: 422 CARD_ACCOUNT_INVALID. \
        POST: 201 al crear, 200 en replay de la misma idempotencyKey (replayed=true), 409 IDEMPOTENCY_KEY_REUSED con distinto contenido. Los rechazos no escriben ni auditan.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}")
public class CardsController {

    private final CardTermsUseCase terms;
    private final CardOpeningCompositionUseCase composition;
    private final CardStatementUseCase statements;
    private final CardMovementUseCase movements;
    private final CardReconciliationUseCase reconciliations;
    private final CardQueryUseCase queries;
    private final SimpleCardQueryUseCase simpleQueries;

    public CardsController(CardTermsUseCase terms, CardOpeningCompositionUseCase composition, CardStatementUseCase statements, CardMovementUseCase movements, CardReconciliationUseCase reconciliations,
                           CardQueryUseCase queries, SimpleCardQueryUseCase simpleQueries) {
        this.terms = terms;
        this.composition = composition;
        this.statements = statements;
        this.movements = movements;
        this.reconciliations = reconciliations;
        this.queries = queries;
        this.simpleQueries = simpleQueries;
    }

    @GetMapping("/cards/simple")
    @Operation(summary = "Consulta simplificada de tarjetas a partir de gastos, deudas y medios de pago")
    public Overview simpleOverview(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return simpleQueries.overview(accountId, asOf);
    }

    @PutMapping("/cards/{paymentMethodId}/configuration")
    @Operation(summary = "Configurar cupo, día de corte y día de pago de un medio de pago tarjeta")
    public Configuration configureSimple(@PathVariable Long accountId, @PathVariable Long paymentMethodId, @RequestBody ConfigurationRequest request) {
        return simpleQueries.configure(accountId, paymentMethodId, request.creditLimit(), request.cutDay(), request.paymentDay());
    }

    private static <T> ResponseEntity<T> created(T body, boolean replayed) {
        return ResponseEntity.status(replayed ? HttpStatus.OK : HttpStatus.CREATED).body(body);
    }

    // ------------------------------------------------------------------------------------------------ terms
    @PostMapping("/card-accounts/{faId}/terms")
    @Operation(summary = "Declarar una nueva version de las condiciones de la tarjeta (cierra la anterior el dia previo; nunca se edita)")
    public ResponseEntity<TermsView> createTerms(@PathVariable Long accountId, @PathVariable Long faId, @RequestBody CreateTermsRequest r) {
        TermsView v = terms.create(accountId, faId, new CreateTerms(r.effectiveFrom(), r.creditLimit(), r.cutRule(), r.cutDay(), r.dueRule(), r.dueDays(), r.dueDay(), r.eaRate(), r.monthlyRate(),
                r.defaultRate(), r.note(), r.idempotencyKey()));
        return created(v, v.replayed());
    }

    @GetMapping("/card-accounts/{faId}/terms")
    @Operation(summary = "Condiciones vigentes de la tarjeta a una fecha (asOf, por defecto hoy)")
    public TermsListView currentTerms(@PathVariable Long accountId, @PathVariable Long faId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return terms.list(accountId, faId, false, asOf);
    }

    @GetMapping("/card-accounts/{faId}/terms/history")
    @Operation(summary = "Historial de versiones de las condiciones (incluye canceladas)")
    public TermsListView termsHistory(@PathVariable Long accountId, @PathVariable Long faId) {
        return terms.list(accountId, faId, true, null);
    }

    // ------------------------------------------------------------------------------------------------ opening composition
    @GetMapping("/card-accounts/{faId}/opening-composition")
    @Operation(summary = "Composicion del saldo inicial: total declarado = capital de compras a cuotas + saldo rotativo")
    public OpeningCompositionView getComposition(@PathVariable Long accountId, @PathVariable Long faId) {
        return composition.get(accountId, faId);
    }

    @PutMapping("/card-accounts/{faId}/opening-composition")
    @Operation(summary = "Declarar la composicion del saldo inicial (el capital a cuotas se calcula y congela; el saldo inicial EF-08 debe ser el rotativo)")
    public ResponseEntity<OpeningCompositionView> setComposition(@PathVariable Long accountId, @PathVariable Long faId, @RequestBody SetOpeningCompositionRequest r) {
        OpeningCompositionView v = composition.set(accountId, faId, new SetComposition(r.declaredTotal(), r.note(), r.idempotencyKey()));
        return ResponseEntity.ok(v);
    }

    // ------------------------------------------------------------------------------------------------ summary
    @GetMapping("/card-accounts/{faId}/summary")
    @Operation(summary = "Resumen de la tarjeta: cupo (limit/used/available), corte y vencimiento, facturado/no facturado, estado y advertencias")
    public CardSummaryView summary(@PathVariable Long accountId, @PathVariable Long faId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return queries.summary(accountId, faId, asOf);
    }

    @GetMapping("/cards/overview")
    @Operation(summary = "Resumen de todas las tarjetas de la cuenta (las inactivas solo si conservan saldo)")
    public CardsOverviewView overview(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return queries.overview(accountId, asOf);
    }

    @GetMapping("/card-accounts/{faId}/billing-periods")
    @Operation(summary = "Periodos de facturacion con cifras calculadas, aplicacion FIFO estimada, estado, overdueKind y extracto declarado vinculado")
    public BillingPeriodsView periods(@PathVariable Long accountId, @PathVariable Long faId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return queries.periods(accountId, faId, asOf, from, to);
    }

    @GetMapping("/cards/obligations")
    @Operation(summary = "Obligaciones de pago de las tarjetas (contrato de lectura para EF-18): total facturado, minimo declarado y saldo pendiente por periodo")
    public ObligationsView obligations(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return queries.obligations(accountId, asOf, from, to);
    }

    // ------------------------------------------------------------------------------------------------ statements
    private static DeclareStatement statement(DeclareStatementRequest r) {
        return new DeclareStatement(r.periodStart(), r.cutDate(), r.dueDate(), r.previousBalance(), r.purchases(), r.installments(), r.interest(), r.fees(), r.otherCharges(), r.credits(), r.payments(),
                r.statementTotal(), r.paymentTotal(), r.minimumPayment(), r.declaredCreditLimit(), r.declaredUsed(), r.declaredAvailable(), r.sourceRef(), r.reason(), r.idempotencyKey());
    }

    @PostMapping("/card-accounts/{faId}/statements")
    @Operation(summary = "Declarar un extracto del banco (inmutable; componentes incoherentes = advertencia, no rechazo)")
    public ResponseEntity<StatementView> declareStatement(@PathVariable Long accountId, @PathVariable Long faId, @RequestBody DeclareStatementRequest r) {
        StatementView v = statements.declare(accountId, faId, statement(r));
        return created(v, v.replayed());
    }

    @GetMapping("/card-accounts/{faId}/statements")
    @Operation(summary = "Listar extractos declarados (status ACTIVE|CANCELLED opcional)")
    public PageView<StatementView> listStatements(@PathVariable Long accountId, @PathVariable Long faId, @RequestParam(required = false) String status) {
        return statements.list(accountId, faId, status);
    }

    @GetMapping("/card-accounts/{faId}/statements/{statementId}")
    @Operation(summary = "Detalle de un extracto declarado")
    public StatementView getStatement(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long statementId) {
        return statements.get(accountId, faId, statementId);
    }

    @PostMapping("/card-accounts/{faId}/statements/{statementId}/cancel")
    @Operation(summary = "Anular un extracto con motivo")
    public StatementView cancelStatement(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long statementId, @RequestBody CancelRequest r) {
        return statements.cancel(accountId, faId, statementId, r.reason());
    }

    @PostMapping("/card-accounts/{faId}/statements/{statementId}/replace")
    @Operation(summary = "Reemplazar un extracto ACTIVE por otro (anula el anterior y declara el nuevo atomicamente, con motivo)")
    public ResponseEntity<StatementView> replaceStatement(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long statementId, @RequestBody DeclareStatementRequest r) {
        StatementView v = statements.replace(accountId, faId, statementId, statement(r));
        return created(v, v.replayed());
    }

    // ------------------------------------------------------------------------------------------------ reconciliation
    @GetMapping("/card-accounts/{faId}/statements/{statementId}/comparison")
    @Operation(summary = "Comparacion por componente: declarado vs calculado (no escribe nada)")
    public StatementComparisonView comparison(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long statementId) {
        return reconciliations.comparison(accountId, faId, statementId);
    }

    @PostMapping("/card-accounts/{faId}/statements/{statementId}/reconciliations")
    @Operation(summary = "Registrar una conciliacion con causas por componente (no ajusta nada; queda STALE si cambian los movimientos relevantes)")
    public ResponseEntity<ReconciliationView> reconcile(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long statementId, @RequestBody RegisterReconciliationRequest r) {
        List<Cause> causes = r.causes() == null ? null : r.causes().stream().map(c -> new Cause(c.component(), c.causeCode(), c.explainedAmount(), c.note())).toList();
        ReconciliationView v = reconciliations.register(accountId, faId, new Register(statementId, causes, r.note(), r.idempotencyKey()));
        return created(v, v.replayed());
    }

    @GetMapping("/card-accounts/{faId}/statements/{statementId}/reconciliations")
    @Operation(summary = "Conciliaciones de un extracto (stale=true cuando los movimientos relevantes cambiaron despues)")
    public List<ReconciliationView> listReconciliations(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long statementId) {
        return reconciliations.list(accountId, faId, statementId);
    }

    // ------------------------------------------------------------------------------------------------ movements
    @PostMapping("/card-accounts/{faId}/movements")
    @Operation(summary = "Registrar un movimiento de tarjeta: cargo (NEW_CHARGE o CLASSIFY_EXISTING_EXPENSE) o credito (REFUND con gasto de origen, CHARGE_REVERSAL, OTHER_CREDIT)")
    public ResponseEntity<MovementView> createMovement(@PathVariable Long accountId, @PathVariable Long faId, @RequestBody CreateMovementRequest r) {
        MovementView v = movements.create(accountId, faId, new CreateMovement(r.kind(), r.recordingMode(), r.amount(), r.movementDate(), r.expenseId(), r.reversedKind(), r.description(), r.idempotencyKey()));
        return created(v, v.replayed());
    }

    @GetMapping("/card-accounts/{faId}/movements")
    @Operation(summary = "Listar movimientos de tarjeta (filtros from, to, kind, status)")
    public MovementPage listMovements(@PathVariable Long accountId, @PathVariable Long faId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) String kind, @RequestParam(required = false) String status,
                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return movements.list(accountId, faId, from, to, kind, status, page, size);
    }

    @GetMapping("/card-accounts/{faId}/movements/{movementId}")
    @Operation(summary = "Detalle de un movimiento de tarjeta")
    public MovementView getMovement(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long movementId) {
        return movements.get(accountId, faId, movementId);
    }

    @PostMapping("/card-accounts/{faId}/movements/{movementId}/cancel")
    @Operation(summary = "Anular un movimiento de tarjeta con motivo")
    public MovementView cancelMovement(@PathVariable Long accountId, @PathVariable Long faId, @PathVariable Long movementId, @RequestBody CancelRequest r) {
        return movements.cancel(accountId, faId, movementId, r.reason());
    }
}
