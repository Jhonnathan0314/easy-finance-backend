CREATE TABLE IF NOT EXISTS project_financing_operations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    financing_plan_id BIGINT NOT NULL,
    operation_type VARCHAR(20) NOT NULL,
    new_planned_amount NUMERIC(19,2) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    CONSTRAINT uq_project_financing_operations_id UNIQUE(account_id,id),
    CONSTRAINT uq_project_financing_operations_key UNIQUE(account_id,project_id,idempotency_key),
    CONSTRAINT fk_project_financing_operations_project FOREIGN KEY(account_id,project_id) REFERENCES projects(account_id,id) ON DELETE RESTRICT,
    CONSTRAINT fk_project_financing_operations_plan FOREIGN KEY(account_id,financing_plan_id) REFERENCES project_financing_plans(account_id,id) ON DELETE RESTRICT,
    CONSTRAINT chk_project_financing_operations_type CHECK(operation_type IN ('REDUCE','RELEASE')),
    CONSTRAINT chk_project_financing_operations_amount CHECK(new_planned_amount >= 0)
);
CREATE INDEX IF NOT EXISTS idx_project_financing_operations_plan ON project_financing_operations(account_id,financing_plan_id);
