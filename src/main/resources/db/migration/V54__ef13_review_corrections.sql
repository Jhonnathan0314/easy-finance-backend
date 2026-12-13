-- EF-13 review corrections: partial commitment realization, immutable budget history
-- and explicit idempotent commitment-to-expense allocations.
ALTER TABLE project_commitments
    ADD COLUMN IF NOT EXISTS realized_amount NUMERIC(19,2) NOT NULL DEFAULT 0;

ALTER TABLE project_commitments
    DROP CONSTRAINT IF EXISTS chk_project_commitments_realized_amount;
ALTER TABLE project_commitments
    ADD CONSTRAINT chk_project_commitments_realized_amount
    CHECK (realized_amount >= 0 AND realized_amount <= expected_amount);

ALTER TABLE project_budget_revisions
    ADD COLUMN IF NOT EXISTS request_hash VARCHAR(64);

CREATE TABLE IF NOT EXISTS project_commitment_allocations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    commitment_id BIGINT NOT NULL,
    expense_id BIGINT NOT NULL,
    expense_allocation_id BIGINT NOT NULL,
    amount NUMERIC(19,2) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_commitment_allocations_id UNIQUE(account_id, id),
    CONSTRAINT uq_project_commitment_allocations_key UNIQUE(account_id, commitment_id, idempotency_key),
    CONSTRAINT fk_project_commitment_allocations_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_commitment_allocations_commitment FOREIGN KEY(account_id, commitment_id) REFERENCES project_commitments(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_commitment_allocations_expense FOREIGN KEY(account_id, expense_id) REFERENCES expenses(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_commitment_allocations_expense_allocation FOREIGN KEY(account_id, expense_allocation_id) REFERENCES project_expense_allocations(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_commitment_allocations_amount CHECK(amount > 0)
);
CREATE INDEX IF NOT EXISTS idx_project_commitment_allocations_commitment ON project_commitment_allocations(account_id, commitment_id);

CREATE OR REPLACE FUNCTION project_budget_revisions_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'project budget revisions are immutable' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_project_budget_revisions_immutable';
END
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_project_budget_revisions_immutable ON project_budget_revisions;
CREATE TRIGGER trg_project_budget_revisions_immutable
    BEFORE UPDATE OR DELETE ON project_budget_revisions
    FOR EACH ROW EXECUTE FUNCTION project_budget_revisions_immutable();

DROP VIEW IF EXISTS v_project_budget_status;
CREATE VIEW v_project_budget_status AS
SELECT p.account_id, p.id AS project_id,
       COALESCE((SELECT SUM(pl.planned_amount) FROM project_budget_lines pl WHERE pl.account_id=p.account_id AND pl.project_id=p.id AND pl.status='ACTIVE'),0)::numeric(19,2) AS current_budget,
       COALESCE((SELECT SUM(ea.amount) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=p.account_id AND ea.project_id=p.id AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'),0)::numeric(19,2) AS executed,
       COALESCE((SELECT SUM(CASE WHEN e.expense_type='INSTALLMENT' THEN ea.amount * (d.total_amount-d.remaining_amount)/NULLIF(d.total_amount,0) ELSE CASE WHEN e.payment_state='PAID' THEN ea.amount ELSE 0 END END) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id LEFT JOIN debts d ON d.account_id=e.account_id AND d.origin_expense_id=e.id AND d.state<>'CANCELLED' WHERE ea.account_id=p.account_id AND ea.project_id=p.id AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'),0)::numeric(19,2) AS paid,
       (COALESCE((SELECT SUM(ea.amount) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=p.account_id AND ea.project_id=p.id AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'),0) - COALESCE((SELECT SUM(CASE WHEN e.expense_type='INSTALLMENT' THEN ea.amount * (d.total_amount-d.remaining_amount)/NULLIF(d.total_amount,0) ELSE CASE WHEN e.payment_state='PAID' THEN ea.amount ELSE 0 END END) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id LEFT JOIN debts d ON d.account_id=e.account_id AND d.origin_expense_id=e.id AND d.state<>'CANCELLED' WHERE ea.account_id=p.account_id AND ea.project_id=p.id AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'),0))::numeric(19,2) AS pending_payment,
       COALESCE((SELECT SUM(c.expected_amount-c.realized_amount) FROM project_commitments c WHERE c.account_id=p.account_id AND c.project_id=p.id AND c.status IN ('PLANNED','COMMITTED')),0)::numeric(19,2) AS committed,
       (COALESCE((SELECT SUM(pl.planned_amount) FROM project_budget_lines pl WHERE pl.account_id=p.account_id AND pl.project_id=p.id AND pl.status='ACTIVE'),0)
        - COALESCE((SELECT SUM(ea.amount) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=p.account_id AND ea.project_id=p.id AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'),0)
        - COALESCE((SELECT SUM(c.expected_amount-c.realized_amount) FROM project_commitments c WHERE c.account_id=p.account_id AND c.project_id=p.id AND c.status IN ('PLANNED','COMMITTED')),0))::numeric(19,2) AS balance_to_commit,
       GREATEST(0, (COALESCE((SELECT SUM(ea.amount) FROM project_expense_allocations ea JOIN expenses e ON e.account_id=ea.account_id AND e.id=ea.expense_id WHERE ea.account_id=p.account_id AND ea.project_id=p.id AND ea.status='ACTIVE' AND e.status='ACTIVE' AND e.source_type <> 'DEBT_PAYMENT'),0)
        + COALESCE((SELECT SUM(c.expected_amount-c.realized_amount) FROM project_commitments c WHERE c.account_id=p.account_id AND c.project_id=p.id AND c.status IN ('PLANNED','COMMITTED')),0)
        - COALESCE((SELECT SUM(pl.planned_amount) FROM project_budget_lines pl WHERE pl.account_id=p.account_id AND pl.project_id=p.id AND pl.status='ACTIVE'),0)))::numeric(19,2) AS overspent
FROM projects p;
