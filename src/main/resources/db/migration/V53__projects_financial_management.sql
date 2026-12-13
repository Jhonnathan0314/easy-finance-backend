-- EF-13: project planning and financial tracking. Additive only; no backfill and no changes to EF-09 views.
CREATE TABLE projects (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    description VARCHAR(1000),
    state VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    scope VARCHAR(20) NOT NULL DEFAULT 'FAMILY',
    owner_participant_id BIGINT,
    planned_start_date DATE,
    planned_end_date DATE,
    actual_start_date DATE,
    actual_end_date DATE,
    version BIGINT NOT NULL DEFAULT 0,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    updated_by BIGINT,
    CONSTRAINT uq_projects_account_id_id UNIQUE (account_id, id),
    CONSTRAINT uq_projects_idempotency UNIQUE (account_id, idempotency_key),
    CONSTRAINT fk_projects_account FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT fk_projects_owner FOREIGN KEY (account_id, owner_participant_id) REFERENCES account_participants(account_id, participant_id) ON DELETE RESTRICT,
    CONSTRAINT chk_projects_state CHECK (state IN ('DRAFT','ACTIVE','ON_HOLD','CLOSED','ARCHIVED')),
    CONSTRAINT chk_projects_scope CHECK (scope IN ('FAMILY','INDIVIDUAL')),
    CONSTRAINT chk_projects_owner CHECK ((scope = 'FAMILY' AND owner_participant_id IS NULL) OR (scope = 'INDIVIDUAL' AND owner_participant_id IS NOT NULL)),
    CONSTRAINT chk_projects_dates CHECK (planned_end_date IS NULL OR planned_start_date IS NULL OR planned_end_date >= planned_start_date),
    CONSTRAINT chk_projects_name CHECK (char_length(btrim(name)) > 0)
);
CREATE INDEX idx_projects_account_state ON projects(account_id, state, id);

CREATE TABLE project_stages (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    sequence_number INTEGER NOT NULL,
    state VARCHAR(20) NOT NULL DEFAULT 'PLANNED',
    planned_start_date DATE,
    planned_end_date DATE,
    actual_start_date DATE,
    actual_end_date DATE,
    version BIGINT NOT NULL DEFAULT 0,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_stages_id UNIQUE(account_id, id),
    CONSTRAINT uq_project_stages_key UNIQUE(account_id, project_id, idempotency_key),
    CONSTRAINT fk_project_stages_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_stages_state CHECK(state IN ('PLANNED','ACTIVE','COMPLETED','CANCELLED')),
    CONSTRAINT chk_project_stages_sequence CHECK(sequence_number > 0),
    CONSTRAINT chk_project_stages_dates CHECK(planned_end_date IS NULL OR planned_start_date IS NULL OR planned_end_date >= planned_start_date)
);

CREATE TABLE project_budget_lines (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    stage_id BIGINT,
    category_id BIGINT,
    name VARCHAR(150) NOT NULL,
    line_type VARCHAR(20) NOT NULL DEFAULT 'DIRECT',
    planned_amount NUMERIC(19,2) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    reason VARCHAR(500),
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_budget_lines_id UNIQUE(account_id, id),
    CONSTRAINT uq_project_budget_lines_key UNIQUE(account_id, project_id, idempotency_key),
    CONSTRAINT fk_project_budget_lines_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_budget_lines_stage FOREIGN KEY(account_id, stage_id) REFERENCES project_stages(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_budget_lines_category FOREIGN KEY(account_id, category_id) REFERENCES categories(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_budget_lines_type CHECK(line_type IN ('DIRECT','CONTINGENCY')),
    CONSTRAINT chk_project_budget_lines_status CHECK(status IN ('ACTIVE','CANCELLED')),
    CONSTRAINT chk_project_budget_lines_amount CHECK(planned_amount >= 0 AND planned_amount < 1000000000000000)
);
CREATE INDEX idx_project_budget_lines_project ON project_budget_lines(account_id, project_id, status);

CREATE TABLE project_budget_revisions (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    budget_line_id BIGINT NOT NULL,
    revision_type VARCHAR(20) NOT NULL,
    previous_amount NUMERIC(19,2),
    new_amount NUMERIC(19,2),
    reason VARCHAR(500) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_budget_revisions_key UNIQUE(account_id, project_id, idempotency_key),
    CONSTRAINT fk_project_budget_revisions_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_budget_revisions_line FOREIGN KEY(account_id, budget_line_id) REFERENCES project_budget_lines(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_budget_revisions_type CHECK(revision_type IN ('INITIAL','INCREASE','DECREASE','REALLOCATION','CANCELLATION'))
);

CREATE TABLE project_expense_allocations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    stage_id BIGINT,
    budget_line_id BIGINT,
    expense_id BIGINT NOT NULL,
    amount NUMERIC(19,2) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    reason VARCHAR(500),
    replaces_allocation_id BIGINT,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    cancelled_at TIMESTAMPTZ,
    cancelled_by BIGINT,
    CONSTRAINT uq_project_expense_allocations_id UNIQUE(account_id, id),
    CONSTRAINT uq_project_expense_allocations_key UNIQUE(account_id, project_id, idempotency_key),
    CONSTRAINT fk_project_expense_allocations_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_expense_allocations_stage FOREIGN KEY(account_id, stage_id) REFERENCES project_stages(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_expense_allocations_line FOREIGN KEY(account_id, budget_line_id) REFERENCES project_budget_lines(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_expense_allocations_expense FOREIGN KEY(account_id, expense_id) REFERENCES expenses(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_expense_allocations_replaces FOREIGN KEY(account_id, replaces_allocation_id) REFERENCES project_expense_allocations(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_expense_allocations_status CHECK(status IN ('ACTIVE','CANCELLED')),
    CONSTRAINT chk_project_expense_allocations_amount CHECK(amount > 0)
);
CREATE INDEX idx_project_expense_allocations_expense ON project_expense_allocations(account_id, expense_id, status);

CREATE TABLE project_commitments (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    stage_id BIGINT,
    budget_line_id BIGINT,
    description VARCHAR(500) NOT NULL,
    expected_amount NUMERIC(19,2) NOT NULL,
    expected_date DATE,
    status VARCHAR(20) NOT NULL DEFAULT 'PLANNED',
    expense_id BIGINT,
    reason VARCHAR(500),
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_commitments_id UNIQUE(account_id, id),
    CONSTRAINT uq_project_commitments_key UNIQUE(account_id, project_id, idempotency_key),
    CONSTRAINT fk_project_commitments_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_commitments_stage FOREIGN KEY(account_id, stage_id) REFERENCES project_stages(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_commitments_line FOREIGN KEY(account_id, budget_line_id) REFERENCES project_budget_lines(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_commitments_expense FOREIGN KEY(account_id, expense_id) REFERENCES expenses(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_commitments_status CHECK(status IN ('PLANNED','COMMITTED','REALIZED','CANCELLED')),
    CONSTRAINT chk_project_commitments_amount CHECK(expected_amount > 0),
    CONSTRAINT chk_project_commitments_realized CHECK((status = 'REALIZED' AND expense_id IS NOT NULL) OR status <> 'REALIZED')
);

CREATE TABLE project_financing_plans (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    source_kind VARCHAR(20) NOT NULL,
    fund_id BIGINT,
    debt_id BIGINT,
    planned_amount NUMERIC(19,2) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_financing_plans_id UNIQUE(account_id, id),
    CONSTRAINT uq_project_financing_plans_key UNIQUE(account_id, project_id, idempotency_key),
    CONSTRAINT fk_project_financing_plans_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_financing_plans_fund FOREIGN KEY(account_id, fund_id) REFERENCES funds(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_financing_plans_debt FOREIGN KEY(account_id, debt_id) REFERENCES debts(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_financing_plans_source CHECK((source_kind = 'OWN_FUNDS' AND fund_id IS NULL AND debt_id IS NULL) OR (source_kind = 'FUND' AND fund_id IS NOT NULL AND debt_id IS NULL) OR (source_kind = 'DEBT' AND fund_id IS NULL AND debt_id IS NOT NULL)),
    CONSTRAINT chk_project_financing_plans_amount CHECK(planned_amount > 0),
    CONSTRAINT chk_project_financing_plans_status CHECK(status IN ('ACTIVE','CANCELLED'))
);

CREATE TABLE project_asset_links (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    stage_id BIGINT,
    asset_id BIGINT NOT NULL,
    role VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    reason VARCHAR(500),
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_asset_links_id UNIQUE(account_id, id),
    CONSTRAINT uq_project_asset_links_key UNIQUE(account_id, project_id, idempotency_key),
    CONSTRAINT fk_project_asset_links_project FOREIGN KEY(account_id, project_id) REFERENCES projects(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_asset_links_stage FOREIGN KEY(account_id, stage_id) REFERENCES project_stages(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_asset_links_asset FOREIGN KEY(account_id, asset_id) REFERENCES assets(account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_asset_links_role CHECK(role IN ('TARGET','RELATED','IMPROVEMENT')),
    CONSTRAINT chk_project_asset_links_status CHECK(status IN ('ACTIVE','CANCELLED'))
);

CREATE OR REPLACE VIEW v_project_budget_status AS
SELECT p.account_id, p.id AS project_id,
       COALESCE((SELECT SUM(pl.planned_amount) FROM project_budget_lines pl WHERE pl.account_id = p.account_id AND pl.project_id = p.id AND pl.status = 'ACTIVE'), 0)::numeric(19,2) AS current_budget,
       COALESCE((SELECT SUM(ea.amount) FROM project_expense_allocations ea JOIN expenses e ON e.account_id = ea.account_id AND e.id = ea.expense_id WHERE ea.account_id = p.account_id AND ea.project_id = p.id AND ea.status = 'ACTIVE' AND e.status = 'ACTIVE'), 0)::numeric(19,2) AS executed,
       COALESCE((SELECT SUM(ea.amount) FROM project_expense_allocations ea JOIN expenses e ON e.account_id = ea.account_id AND e.id = ea.expense_id WHERE ea.account_id = p.account_id AND ea.project_id = p.id AND ea.status = 'ACTIVE' AND e.status = 'ACTIVE' AND e.payment_state = 'PAID'), 0)::numeric(19,2) AS paid,
       COALESCE((SELECT SUM(c.expected_amount) FROM project_commitments c WHERE c.account_id = p.account_id AND c.project_id = p.id AND c.status IN ('PLANNED','COMMITTED')), 0)::numeric(19,2) AS committed
FROM projects p;

CREATE INDEX idx_project_commitments_project ON project_commitments(account_id, project_id, status);
CREATE INDEX idx_project_financing_plans_project ON project_financing_plans(account_id, project_id, status);
