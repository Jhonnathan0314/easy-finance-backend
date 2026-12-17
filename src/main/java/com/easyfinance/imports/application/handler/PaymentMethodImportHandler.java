package com.easyfinance.imports.application.handler;

import com.easyfinance.catalogs.application.command.CreatePaymentMethodCommand;
import com.easyfinance.catalogs.application.port.in.CreatePaymentMethodPort;
import com.easyfinance.catalogs.application.port.out.PaymentMethodRepositoryPort;
import com.easyfinance.catalogs.domain.model.PaymentMethodType;
import com.easyfinance.imports.application.ImportContext;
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
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class PaymentMethodImportHandler implements ImportHandler {

    static final String NAME = "name";
    static final String TYPE = "type";
    static final String DESCRIPTION = "description";
    static final String STATUS = "status";

    private static final Map<String, String> TYPES = RowReader.choices(
            "EFECTIVO", "CASH", "CASH", "CASH",
            "CUENTABANCARIA", "BANK_ACCOUNT", "BANK_ACCOUNT", "BANK_ACCOUNT", "CUENTA BANCARIA", "BANK_ACCOUNT",
            "TARJETACREDITO", "CREDIT_CARD", "CREDIT_CARD", "CREDIT_CARD", "TARJETA CREDITO", "CREDIT_CARD", "TARJETA DE CREDITO", "CREDIT_CARD",
            "TARJETADEBITO", "DEBIT_CARD", "DEBIT_CARD", "DEBIT_CARD", "TARJETA DEBITO", "DEBIT_CARD", "TARJETA DE DEBITO", "DEBIT_CARD",
            "BILLETERADIGITAL", "DIGITAL_WALLET", "DIGITAL_WALLET", "DIGITAL_WALLET", "BILLETERA DIGITAL", "DIGITAL_WALLET",
            "OTRO", "OTHER", "OTHER", "OTHER");
    private static final Map<String, String> STATUSES = RowReader.choices(
            "ACTIVO", "ACTIVE", "ACTIVE", "ACTIVE", "INACTIVO", "INACTIVE", "INACTIVE", "INACTIVE");

    static final List<ColumnSpec> COLUMNS = List.of(
            ColumnSpec.of(NAME, "Nombre", ColumnSpec.Kind.TEXT).required().example("Nequi")
                    .description("Nombre del medio de pago. No puede repetirse entre los activos.").build(),
            ColumnSpec.of(TYPE, "Tipo", ColumnSpec.Kind.TEXT).required().example("BilleteraDigital")
                    .values("Efectivo", "CuentaBancaria", "TarjetaCredito", "TarjetaDebito", "BilleteraDigital", "Otro")
                    .description("Efectivo, CuentaBancaria, TarjetaCredito, TarjetaDebito, BilleteraDigital u Otro (también se aceptan CASH, BANK_ACCOUNT, CREDIT_CARD, DEBIT_CARD, DIGITAL_WALLET, OTHER).").build(),
            ColumnSpec.of(DESCRIPTION, "Descripción", ColumnSpec.Kind.TEXT).example("Billetera personal")
                    .description("Texto libre opcional.").aliases("Descripcion").build(),
            ColumnSpec.of(STATUS, "Estado", ColumnSpec.Kind.TEXT).example("ACTIVO").values("ACTIVO", "INACTIVO")
                    .description("ACTIVO (por defecto si queda vacío) o INACTIVO.").build()
    );

    private final PaymentMethodRepositoryPort paymentMethodRepository;
    private final CreatePaymentMethodPort createPaymentMethodPort;

    public PaymentMethodImportHandler(PaymentMethodRepositoryPort paymentMethodRepository, CreatePaymentMethodPort createPaymentMethodPort) {
        this.paymentMethodRepository = paymentMethodRepository;
        this.createPaymentMethodPort = createPaymentMethodPort;
    }

    @Override
    public ImportType type() {
        return ImportType.PAYMENT_METHODS;
    }

    @Override
    public TableSpec tableSpec() {
        return new TableSpec(COLUMNS, List.of("MediosPago", "Medios de pago"));
    }

    @Override
    public TemplateSpec template(ImportContext ctx) {
        return new TemplateSpec("easy-finance-plantilla-medios-de-pago.xlsx", "Importación de medios de pago",
                TemplateTexts.instructions("Crea medios de pago en la cuenta (solo administradores).", List.of(
                        "• Un medio de pago activo con el mismo nombre se rechaza: no se sobrescribe ni se duplica.",
                        "• Vincular un medio de pago a una cuenta financiera se hace desde el módulo de liquidez, no desde esta importación.")),
                COLUMNS,
                List.of(List.of("Nequi", "BilleteraDigital", "Billetera personal", "ACTIVO"), List.of("Efectivo casa", "Efectivo", "", "ACTIVO")),
                Map.of());
    }

    @Override
    public ImportAnalysis analyze(ImportContext ctx, ImportTable table) {
        List<AnalyzedRow> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ImportTable.Row tableRow : table.rows()) {
            RowReader row = new RowReader(tableRow, COLUMNS);
            String name = row.requiredText(NAME);
            String typeName = row.choice(TYPE, true, TYPES);
            String description = row.text(DESCRIPTION);
            String status = row.isBlank(STATUS) ? "ACTIVE" : row.choice(STATUS, false, STATUSES);
            if (name != null && name.length() > 120) {
                row.error(NAME, "TEXT_TOO_LONG", "supera los 120 caracteres permitidos.");
            }
            if (!row.hasErrors()) {
                String normalized = name.trim().toLowerCase(Locale.ROOT);
                if (!seen.add(normalized)) {
                    row.error(NAME, "PAYMENT_METHOD_DUPLICATED_IN_FILE", "el medio de pago «" + name + "» está repetido en el archivo.");
                } else if (paymentMethodRepository.existsActiveByAccountIdAndNormalizedName(ctx.accountId(), normalized)) {
                    row.error(NAME, "PAYMENT_METHOD_ALREADY_EXISTS", "el medio de pago «" + name + "» ya existe; no se sobrescribe.");
                }
            }
            rows.add(new AnalyzedRow(row.rowNumber(), row.errors(), row.warnings(), row.values(),
                    row.hasErrors() ? null : new Payload(name.trim(), description, PaymentMethodType.valueOf(typeName), status)));
        }
        return new ImportAnalysis(rows, null);
    }

    @Override
    public Execution execute(ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows) {
        List<Long> ids = new ArrayList<>();
        for (AnalyzedRow row : rows) {
            Payload p = (Payload) row.payload();
            ids.add(RowExecution.run(row.rowNumber(), () -> {
                var created = createPaymentMethodPort.createPaymentMethod(new CreatePaymentMethodCommand(ctx.accountId(), p.name(), p.description(), p.type()));
                if ("INACTIVE".equals(p.status())) {
                    paymentMethodRepository.findByAccountIdAndId(ctx.accountId(), created.id()).ifPresent(m -> paymentMethodRepository.save(m.deactivate()));
                }
                return created.id();
            }));
        }
        return new Execution(ids.size(), Map.of("paymentMethodIds", ids));
    }

    private record Payload(String name, String description, PaymentMethodType type, String status) {
    }
}
