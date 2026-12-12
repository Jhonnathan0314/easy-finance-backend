package com.easyfinance.liquidity.entrypoint.rest;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.FinancialAccounts;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.OpeningBalances;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.PaymentMethodLinks;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.Queries;
import com.easyfinance.liquidity.application.response.LiquidityViews.BalanceView;
import com.easyfinance.liquidity.application.response.LiquidityViews.FinancialAccountView;
import com.easyfinance.liquidity.application.response.LiquidityViews.LedgerPage;
import com.easyfinance.liquidity.application.response.LiquidityViews.LinkView;
import com.easyfinance.liquidity.application.response.LiquidityViews.OpeningBalanceView;
import com.easyfinance.liquidity.application.response.LiquidityViews.PaymentMethodLinkView;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.CreateFinancialAccountRequest;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.OpeningBalanceRequest;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.PaymentMethodLinkRequest;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.UpdateFinancialAccountRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@Tag(name = "Financial accounts and balances (EF-08)", description = """
        Cuentas financieras (efectivo, bancos, billeteras, tarjetas de credito como pasivo), saldo de apertura, historial de vinculos medio de pago -> cuenta y saldos calculados. \
        Lectura: cualquier miembro activo; escritura: ADMIN de una cuenta ACTIVA (MEMBER -> 403 ACCOUNT_ADMIN_REQUIRED, archivada -> 403 ACCOUNT_NOT_ACTIVE, no miembro -> 404 ACCOUNT_NOT_FOUND). \
        Saldo = apertura (al CIERRE de balanceDate) + movimientos con fecha posterior. Los movimientos sin cuenta no se imputan: se muestran en unassigned/dataWarnings (UNASSIGNED_MOVEMENTS). \
        completeness=COMPLETE solo sin limitaciones; si no PARTIAL con limitations[] concretas (EF-09: prestamos recibidos, dinero prestado y cobros ya estan integrados; los datos sin cuenta van en dataWarnings). \
        Errores: FINANCIAL_ACCOUNT_NOT_FOUND, FINANCIAL_ACCOUNT_NAME_DUPLICATED, FINANCIAL_ACCOUNT_HAS_BALANCE, FINANCIAL_ACCOUNT_IN_USE, FINANCIAL_ACCOUNT_INACTIVE, FINANCIAL_ACCOUNT_NOT_INITIALIZED, \
        OPENING_BALANCE_DATE_IN_FUTURE, OPENING_BALANCE_COVERS_TRANSFERS, IDEMPOTENCY_KEY_REUSED, PAYMENT_METHOD_KIND_MISMATCH, LINK_EFFECTIVE_FROM_BEFORE_OPENING, LINK_EFFECTIVE_FROM_NOT_AFTER_CURRENT, \
        ASOF_IN_FUTURE, ASOF_BEFORE_OPENING. Errores: {code,message}.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}")
public class FinancialAccountsController {

    private final FinancialAccounts accounts;
    private final OpeningBalances openings;
    private final PaymentMethodLinks links;
    private final Queries queries;

    public FinancialAccountsController(FinancialAccounts accounts, OpeningBalances openings, PaymentMethodLinks links, Queries queries) {
        this.accounts = accounts;
        this.openings = openings;
        this.links = links;
        this.queries = queries;
    }

    @PostMapping("/financial-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear cuenta financiera (ADMIN)")
    public FinancialAccountView create(@PathVariable Long accountId, @Valid @RequestBody CreateFinancialAccountRequest request) {
        return accounts.create(accountId, new LiquidityPorts.CreateFinancialAccount(request.name(), request.kind(), request.ownerParticipantId()));
    }

    @GetMapping("/financial-accounts")
    @Operation(summary = "Listar cuentas financieras (miembros)")
    public List<FinancialAccountView> list(@PathVariable Long accountId, @RequestParam(required = false) String status, @RequestParam(required = false) FinancialAccountKind kind) {
        return accounts.list(accountId, status, kind);
    }

    @GetMapping("/financial-accounts/{id}")
    @Operation(summary = "Detalle de una cuenta financiera (miembros)")
    public FinancialAccountView get(@PathVariable Long accountId, @PathVariable Long id) {
        return accounts.get(accountId, id);
    }

    @PatchMapping("/financial-accounts/{id}")
    @Operation(summary = "Actualizar nombre, titular o estado (ADMIN; inactivar exige saldo 0 y sin uso)")
    public FinancialAccountView update(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody UpdateFinancialAccountRequest request) {
        return accounts.update(accountId, id, new LiquidityPorts.UpdateFinancialAccount(request.name(), request.ownerParticipantId(), request.clearOwner(), request.status()));
    }

    @PutMapping("/financial-accounts/{id}/opening-balance")
    @Operation(summary = "Registrar el saldo de apertura al cierre de balanceDate (ADMIN; idempotente por idempotencyKey; reemplaza y audita el anterior)")
    public OpeningBalanceView openingBalance(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody OpeningBalanceRequest request) {
        return openings.set(accountId, id, new LiquidityPorts.SetOpeningBalance(request.balanceDate(), request.amount(), request.note(), request.idempotencyKey()));
    }

    @GetMapping("/financial-accounts/{id}/balance")
    @Operation(summary = "Saldo calculado de una cuenta a una fecha (miembros)")
    public BalanceView balance(@PathVariable Long accountId, @PathVariable Long id, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return queries.balance(accountId, id, asOf);
    }

    @GetMapping("/financial-accounts/{id}/movements")
    @Operation(summary = "Libro de movimientos con saldo corrido (miembros)")
    public LedgerPage movements(@PathVariable Long accountId, @PathVariable Long id, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return queries.movements(accountId, id, from, to, page, size);
    }

    @PutMapping("/payment-methods/{paymentMethodId}/financial-account")
    @Operation(summary = "Vincular (o desvincular con financialAccountId null) un medio de pago a una cuenta financiera con vigencia (ADMIN); nunca reinterpreta movimientos anteriores")
    public PaymentMethodLinkView link(@PathVariable Long accountId, @PathVariable Long paymentMethodId, @Valid @RequestBody PaymentMethodLinkRequest request) {
        return links.set(accountId, paymentMethodId, request.financialAccountId(), request.effectiveFrom());
    }

    @GetMapping("/payment-methods/{paymentMethodId}/financial-account/history")
    @Operation(summary = "Historial de vinculos de un medio de pago (miembros)")
    public List<LinkView> linkHistory(@PathVariable Long accountId, @PathVariable Long paymentMethodId) {
        return links.history(accountId, paymentMethodId);
    }
}
