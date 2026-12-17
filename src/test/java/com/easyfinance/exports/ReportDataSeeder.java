package com.easyfinance.exports;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;

/** Datos sintéticos coherentes para el informe (noviembre 2026; «hoy» de las pruebas = 2026-12-10). */
final class ReportDataSeeder {

    final JdbcTemplate jdbc;
    final long accountId;
    final long participantId;
    long catExpense, catParent, catIncome, pm, bank, cash, debt, receivable;

    ReportDataSeeder(JdbcTemplate jdbc, long accountId, long participantId) {
        this.jdbc = jdbc;
        this.accountId = accountId;
        this.participantId = participantId;
    }

    long insert(String sql, Object... args) {
        return jdbc.queryForObject(sql + " RETURNING id", Long.class, args);
    }

    ReportDataSeeder seed() {
        long n = System.nanoTime();
        catParent = insert("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?)", accountId, "Hogar", "hogar" + n, "EXPENSE", "ACTIVE");
        catExpense = insert("INSERT INTO categories (account_id, name, normalized_name, type, status, parent_category_id) VALUES (?,?,?,?,?,?)", accountId, "Mercado", "mercado" + n, "EXPENSE", "ACTIVE", catParent);
        catIncome = insert("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?)", accountId, "Salario", "salario" + n, "INCOME", "ACTIVE");
        pm = insert("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?)", accountId, "Débito Banco", "debito" + n, "BANK_ACCOUNT", "ACTIVE");
        bank = insert("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, status) VALUES (?,?,?,?,?)", accountId, "Cuenta Banco", "banco" + n, "BANK_ACCOUNT", "ACTIVE");
        cash = insert("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, status) VALUES (?,?,?,?,?)", accountId, "Efectivo", "efectivo" + n, "CASH", "ACTIVE");
        jdbc.update("INSERT INTO financial_account_opening_balances (account_id, financial_account_id, balance_date, amount, status, idempotency_key, request_hash) VALUES (?,?,?,?,'ACTIVE',?,?)",
                accountId, bank, LocalDate.parse("2026-10-01"), 1_000_000, "ob1-" + n, "h");
        jdbc.update("INSERT INTO financial_account_opening_balances (account_id, financial_account_id, balance_date, amount, status, idempotency_key, request_hash) VALUES (?,?,?,?,'ACTIVE',?,?)",
                accountId, cash, LocalDate.parse("2026-10-01"), 100_000, "ob2-" + n, "h");
        jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from, status) VALUES (?,?,?,?, 'ACTIVE')", accountId, pm, bank, LocalDate.parse("2026-10-01"));

        // ingresos: uno normal, uno con período asignado diciembre, uno cancelado
        income(3_000_000, "2026-11-05", "ACTIVE", null, null, "Nómina noviembre");
        income(500_000, "2026-11-20", "ACTIVE", 2026, 12, "Bono asignado a diciembre");
        income(999, "2026-11-07", "CANCELLED", null, null, "Ingreso cancelado");

        // deuda manual con un pago (capital + intereses)
        debt = insert("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, start_date, end_date, state, scheduled_total_amount, installment_count, installment_amount) "
                + "VALUES (?,?,'MANUAL','Crédito libre inversión',1200000,1050000,?,?, 'ACTIVE', 1200000, 12, 100000)", accountId, participantId, LocalDate.parse("2026-01-10"), LocalDate.parse("2027-01-10"));
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',1200000,?,'EXACT','NONE','ACTIVE')",
                accountId, debt, LocalDate.parse("2026-01-10"));
        long dp = insert("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, payment_date, status, capital_amount, interest_amount, cashflow_treatment, payment_method_id) "
                + "VALUES (?,?,?,'INSTALLMENT',200000,?, 'ACTIVE',150000,50000,'CASH_OUTFLOW',?)", accountId, debt, participantId, LocalDate.parse("2026-11-15"), pm);
        // gasto manual normal + cancelado + gasto técnico del pago (conciliado con un gasto original)
        expense(200_000, "2026-11-10", "ACTIVE", "MANUAL", null, null, "Mercado de la semana");
        expense(100_000, "2026-11-12", "CANCELLED", "MANUAL", null, null, "Gasto cancelado");
        long technical = expense(200_000, "2026-11-15", "ACTIVE", "DEBT_PAYMENT", dp, null, "Pago de deuda (técnico)");
        jdbc.update("UPDATE expenses SET source_debt_id = ? WHERE id = ?", debt, technical);
        long original = expense(200_000, "2026-11-15", "ACTIVE", "MANUAL", null, null, "Cuota del crédito pagada desde el banco");
        jdbc.update("UPDATE expenses SET reconciled_debt_payment_id = ?, reconciliation_difference_treatment = 'PAYMENT_ONLY', reconciled_at = NOW(), reconciled_by = (SELECT user_id FROM participants WHERE id = ?) WHERE id = ?",
                dp, participantId, original);

        // cuenta por cobrar con un cobro (capital + interés)
        long cp = insert("INSERT INTO counterparties (account_id, name, normalized_name, status) VALUES (?,?,?,'ACTIVE')", accountId, "Pedro Pérez", "pedro" + n);
        receivable = insert("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, prior_recovery_evidence, originated_precision, opening_principal, disbursed_principal_registered, "
                + "recovered_principal_registered, interest_collected_registered, principal_outstanding, ledger_revision) VALUES (?,?,?,?,'ACTIVE','NONE','UNKNOWN',500000,0,100000,10000,400000,2)",
                accountId, cp, participantId, "Préstamo a Pedro");
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, date_precision, cash_effect, status) VALUES (?,?,'OPENING_BALANCE',500000,0,'UNKNOWN','NONE','ACTIVE')", accountId, receivable);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect, cash_none_reason, notes, status, payment_method_id) "
                + "VALUES (?,?,'COLLECTION',100000,10000,?,'EXACT','NONE','NON_CASH','cobro registrado sin caja','ACTIVE',?)", accountId, receivable, LocalDate.parse("2026-11-25"), pm);

        // transferencia entre cuentas propias
        jdbc.update("INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, transfer_subtype, description, status, idempotency_key, request_hash) "
                + "VALUES (?,?,?,50000,?, 'ASSET_TRANSFER','CASH_WITHDRAWAL','Retiro de efectivo','ACTIVE',?, 'h')", accountId, bank, cash, LocalDate.parse("2026-11-18"), "tr-" + n);

        // fondo con meta y dos aportes (uno posterior al corte de noviembre)
        long fund = insert("INSERT INTO funds (account_id, name, normalized_name, kind, scope, target_amount, target_date, target_date_precision, state, idempotency_key, request_hash) "
                + "VALUES (?,?,?,'FUTURE_EXPENSE','FAMILY',1000000,?, 'EXACT','ACTIVE',?, 'h')", accountId, "Vacaciones", "vacaciones" + n, LocalDate.parse("2027-06-01"), "fund-" + n);
        jdbc.update("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, funding_mode, participant_id, status, idempotency_key, request_hash) VALUES (?,?,'CONTRIBUTION',100000,?,'VIRTUAL',?, 'ACTIVE',?, 'h')",
                accountId, fund, LocalDate.parse("2026-11-02"), participantId, "fm1-" + n);
        jdbc.update("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, funding_mode, participant_id, status, idempotency_key, request_hash) VALUES (?,?,'CONTRIBUTION',50000,?,'VIRTUAL',?, 'ACTIVE',?, 'h')",
                accountId, fund, LocalDate.parse("2026-12-05"), participantId, "fm2-" + n);

        // activos: uno valorado y vinculado a la deuda al 100%, otro SIN valoración (valor desconocido)
        long house = insert("INSERT INTO assets (account_id, name, normalized_name, kind, scope, idempotency_key, request_hash) VALUES (?,?,?,'REAL_ESTATE','FAMILY',?, 'h')", accountId, "Apartamento", "apto" + n, "as1-" + n);
        jdbc.update("INSERT INTO asset_ownership_versions (account_id, asset_id, effective_from, percent, idempotency_key, request_hash) VALUES (?,?,?,100,?, 'h')", accountId, house, LocalDate.parse("2020-01-01"), "ow1-" + n);
        jdbc.update("INSERT INTO asset_valuations (account_id, asset_id, valuation_date, amount, method, idempotency_key, request_hash) VALUES (?,?,?,300000000,'APPRAISAL',?, 'h')", accountId, house, LocalDate.parse("2026-06-01"), "av1-" + n);
        jdbc.update("INSERT INTO asset_debt_links (account_id, asset_id, debt_id, idempotency_key, request_hash) VALUES (?,?,?,?, 'h')", accountId, house, debt, "ad1-" + n);
        long car = insert("INSERT INTO assets (account_id, name, normalized_name, kind, scope, idempotency_key, request_hash) VALUES (?,?,?,'VEHICLE','FAMILY',?, 'h')", accountId, "Carro sin avalúo", "carro" + n, "as2-" + n);
        jdbc.update("INSERT INTO asset_ownership_versions (account_id, asset_id, effective_from, percent, idempotency_key, request_hash) VALUES (?,?,?,100,?, 'h')", accountId, car, LocalDate.parse("2024-01-01"), "ow2-" + n);

        // proyecto, recurrencia y presupuesto
        long project = insert("INSERT INTO projects (account_id, name, state, scope, idempotency_key, request_hash) VALUES (?,?,'ACTIVE','FAMILY',?, 'h')", accountId, "Remodelación", "pr-" + n);
        jdbc.update("INSERT INTO project_budget_lines (account_id, project_id, category_id, name, line_type, planned_amount, status, idempotency_key, request_hash) VALUES (?,?,?,?, 'DIRECT',5000000,'ACTIVE',?, 'h')",
                accountId, project, catExpense, "Materiales", "pbl-" + n);
        long rule = insert("INSERT INTO recurrence_rules (account_id, kind, description, amount, frequency, day_spec, start_on, state, idempotency_key, request_hash) VALUES (?,'EXPENSE','Arriendo',900000,'MONTHLY','DAY:5',?,'ACTIVE',?, 'h')",
                accountId, LocalDate.parse("2026-01-05"), "rr-" + n);
        jdbc.update("INSERT INTO recurrence_occurrences (account_id, rule_id, occurrence_key, scheduled_on, amount, state, source_hash) VALUES (?,?,?,?,900000,'PLANNED','h')", accountId, rule, "occ-" + n, LocalDate.parse("2026-12-15"));
        long budget = insert("INSERT INTO budgets (account_id, year, month, status, name, period_type) VALUES (?,2026,11,'ACTIVE','Presupuesto noviembre','CALENDAR_MONTH')", accountId);
        jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?,?,?,?,400000,'ACTIVE','MANUAL')", accountId, budget, catExpense, "Mercado");
        return this;
    }

    void income(int amount, String date, String status, Integer year, Integer month, String description) {
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status, financial_account_id, assigned_period_year, assigned_period_month) VALUES (?,?,?,?,?,'COP',?,?,?,?,?)",
                accountId, catIncome, participantId, description, amount, LocalDate.parse(date), status, bank, year, month);
    }

    long expense(int amount, String date, String status, String sourceType, Long sourceDebtPaymentId, Long unused, String description) {
        return insert("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type, source_debt_payment_id) "
                + "VALUES (?,?,?,?,?,?,'COP',?, 'PAID',?, 'SIMPLE',?,?)", accountId, catExpense, pm, participantId, description, amount, LocalDate.parse(date), status, sourceType, sourceDebtPaymentId);
    }
}
