package com.easyfinance.exports.report;

import java.util.Map;

/** Traducción al español de los códigos internos que aparecen en el informe. Un código desconocido se muestra tal cual (nunca vacío). */
final class Labels {

    private Labels() {
    }

    private static final Map<String, String> ES = Map.ofEntries(
            // estados genéricos
            Map.entry("ACTIVE", "Activo"), Map.entry("INACTIVE", "Inactivo"), Map.entry("CANCELLED", "Cancelado"), Map.entry("ARCHIVED", "Archivado"),
            Map.entry("CLOSED", "Cerrado"), Map.entry("PAID", "Pagado"), Map.entry("PENDING", "Pendiente"), Map.entry("PARTIAL", "Parcial"),
            Map.entry("IN_POCKET", "En bolsillo"), Map.entry("VOIDED", "Anulado"), Map.entry("DRAFT", "Borrador"), Map.entry("ON_HOLD", "En pausa"),
            Map.entry("DISPOSED", "Vendido"), Map.entry("PLANNED", "Planeado"), Map.entry("COMMITTED", "Comprometido"), Map.entry("REALIZED", "Realizado"),
            Map.entry("COMPLETED", "Completado"), Map.entry("PAUSED", "Pausado"), Map.entry("ACHIEVED", "Logrado"), Map.entry("SKIPPED", "Omitido"),
            Map.entry("GENERATED", "Generado"), Map.entry("MATCHED", "Conciliado"), Map.entry("DIFFERENCE_OPEN", "Diferencia abierta"),
            Map.entry("DIFFERENCE_EXPLAINED", "Diferencia explicada"),
            // fiabilidad
            Map.entry("CONFIRMED", "Confirmado"), Map.entry("ESTIMATED", "Estimado"), Map.entry("UNKNOWN", "Desconocido"), Map.entry("COMPLETE", "Completo"),
            Map.entry("PARTIAL_EF09_PENDING", "Parcial"), Map.entry("DECLARED", "Declarado"),
            // gastos
            Map.entry("SIMPLE", "Simple"), Map.entry("INSTALLMENT", "A cuotas"), Map.entry("MANUAL", "Manual"), Map.entry("IMPORT", "Importado"),
            Map.entry("DEBT_PAYMENT", "Generado por pago de deuda (técnico)"), Map.entry("INSTALLMENT_EXPENSE", "Compra a cuotas"),
            Map.entry("PAYMENT_ONLY", "Solo el pago"), Map.entry("PAYMENT_PLUS_EXCESS", "Pago más excedente"),
            // deudas
            Map.entry("STANDARD", "Estándar"), Map.entry("INTEREST_ONLY", "Solo intereses"), Map.entry("CAPITAL_PAYMENT", "Abono a capital"),
            Map.entry("CASH_OUTFLOW", "Sale dinero"), Map.entry("ALREADY_WITHHELD", "Ya descontado del ingreso"),
            Map.entry("INITIAL_PRINCIPAL", "Capital inicial"), Map.entry("ADDITIONAL_DISBURSEMENT", "Desembolso adicional"),
            Map.entry("CASH_INFLOW", "Entra dinero"), Map.entry("NONE", "Sin efecto en caja"),
            // cuentas por cobrar
            Map.entry("OPENING_BALANCE", "Saldo inicial"), Map.entry("DISBURSEMENT", "Desembolso"), Map.entry("COLLECTION", "Cobro"),
            Map.entry("FAMILY", "Familia"), Map.entry("FRIEND", "Amigo"), Map.entry("OTHER", "Otro"),
            Map.entry("EXACT", "Exacta"), Map.entry("APPROXIMATE", "Aproximada"), Map.entry("MONTH", "Mes"), Map.entry("YEAR", "Año"),
            // cuentas financieras / medios de pago / tarjetas
            Map.entry("CASH", "Efectivo"), Map.entry("BANK_ACCOUNT", "Cuenta bancaria"), Map.entry("DIGITAL_WALLET", "Billetera digital"),
            Map.entry("CREDIT_CARD", "Tarjeta de crédito"), Map.entry("DEBIT_CARD", "Tarjeta débito"),
            Map.entry("ASSET_TRANSFER", "Transferencia entre cuentas"), Map.entry("LIABILITY_PAYMENT", "Pago de tarjeta"), Map.entry("CASH_WITHDRAWAL", "Retiro de efectivo"),
            Map.entry("INTEREST", "Intereses"), Map.entry("LATE_INTEREST", "Intereses de mora"), Map.entry("FEE", "Comisión"), Map.entry("INSURANCE", "Seguro"),
            Map.entry("TAX", "Impuesto"), Map.entry("OTHER_CHARGE", "Otro cargo"), Map.entry("REFUND", "Reembolso"), Map.entry("CHARGE_REVERSAL", "Reverso de cargo"),
            Map.entry("OTHER_CREDIT", "Otro crédito"), Map.entry("CHARGE", "Cargo"), Map.entry("CREDIT", "Abono"),
            // fondos
            Map.entry("FUTURE_EXPENSE", "Gasto futuro"), Map.entry("RECURRING", "Recurrente"), Map.entry("CONTINGENCY", "Contingencia"),
            Map.entry("INDIVIDUAL", "Individual"), Map.entry("CONTRIBUTION", "Aporte"), Map.entry("WITHDRAWAL", "Retiro"), Map.entry("UTILIZATION", "Uso en gasto"),
            Map.entry("VIRTUAL", "Virtual (reserva)"), Map.entry("TRANSFERRED", "Con transferencia"),
            Map.entry("LOW", "Baja"), Map.entry("MEDIUM", "Media"), Map.entry("HIGH", "Alta"), Map.entry("CRITICAL", "Crítica"),
            // activos
            Map.entry("REAL_ESTATE", "Inmueble"), Map.entry("LAND", "Terreno"), Map.entry("VEHICLE", "Vehículo"), Map.entry("MOVABLE", "Bien mueble"),
            Map.entry("BUSINESS_INTEREST", "Participación en negocio"),
            Map.entry("PURCHASE_COST", "Costo de compra"), Map.entry("APPRAISAL", "Avalúo"), Map.entry("COMMERCIAL_ESTIMATE", "Estimación comercial"),
            Map.entry("CADASTRAL", "Catastral"), Map.entry("MARKET_REFERENCE", "Referencia de mercado"), Map.entry("USER_DECLARED", "Declarado por el usuario"),
            Map.entry("DISPOSAL", "Venta"), Map.entry("ACQUISITION", "Adquisición"), Map.entry("IMPROVEMENT", "Mejora"), Map.entry("MAINTENANCE", "Mantenimiento"),
            Map.entry("RECOGNIZED", "Reconocido"), Map.entry("NOT_RECOGNIZED", "Sin valoración"),
            // proyectos
            Map.entry("DIRECT", "Directa"), Map.entry("OWN_FUNDS", "Fondos propios"), Map.entry("FUND", "Fondo"), Map.entry("DEBT", "Deuda"),
            // recurrencias
            Map.entry("EXPENSE", "Gasto"), Map.entry("INCOME", "Ingreso"), Map.entry("DAILY", "Diaria"), Map.entry("WEEKLY", "Semanal"),
            Map.entry("MONTHLY", "Mensual"), Map.entry("YEARLY", "Anual"), Map.entry("BIWEEKLY", "Quincenal"), Map.entry("QUARTERLY", "Trimestral"),
            Map.entry("CYCLE", "Por ciclo"), Map.entry("DUE", "Vencida"), Map.entry("CONFIRMED_EXTERNALLY", "Confirmada externamente"),
            // participantes
            Map.entry("ACCOUNT_ADMIN", "Administrador"), Map.entry("ACCOUNT_MEMBER", "Miembro"),
            // presupuestos
            Map.entry("CALENDAR_MONTH", "Mes calendario"), Map.entry("FINANCIAL_CYCLE", "Ciclo financiero"), Map.entry("DEBT_INSTALLMENT", "Cuota de deuda"),
            // conciliaciones
            Map.entry("UNREGISTERED_MOVEMENT", "Movimiento no registrado"), Map.entry("TIMING", "Diferencia de fechas"), Map.entry("BANK_FEE", "Comisión bancaria"),
            Map.entry("DATA_ERROR", "Error de datos"), Map.entry("PENDING_EF09", "Pendiente"),
            // compromisos futuros
            Map.entry("CARD_DUE", "Vencimiento de tarjeta"), Map.entry("RECURRENCE", "Recurrencia"), Map.entry("FUND_TARGET", "Meta de fondo"),
            Map.entry("PROJECT_COMMITMENT", "Compromiso de proyecto"), Map.entry("DEBT_END", "Fin de deuda"), Map.entry("DEBT_INSTALLMENT_PLAN", "Cuota de deuda presupuestada")
    );

    static String es(String code) {
        if (code == null) {
            return null;
        }
        return ES.getOrDefault(code, code);
    }
}
