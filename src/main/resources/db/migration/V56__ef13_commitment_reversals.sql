-- EF-13 final correction: a commitment realization can be reversed without
-- changing the original expense or creating a financial movement.
ALTER TABLE project_commitment_allocations
    ADD COLUMN IF NOT EXISTS reversed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS reversal_reason VARCHAR(500),
    ADD COLUMN IF NOT EXISTS reversal_idempotency_key VARCHAR(100),
    ADD COLUMN IF NOT EXISTS reversal_request_hash VARCHAR(64);

CREATE UNIQUE INDEX IF NOT EXISTS uq_project_commitment_allocations_reversal_key
    ON project_commitment_allocations(account_id, reversal_idempotency_key)
    WHERE reversal_idempotency_key IS NOT NULL;
