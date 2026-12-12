-- EF-10 (2/3): fund movements. Additive: a new table only. The balance of a fund is the sum of its ACTIVE movements (never persisted).
-- A movement never creates an expense / income / transfer: TRANSFERRED contributions only REFERENCE an existing ASSET_TRANSFER (V37), utilizations only REFERENCE an existing expense.
-- Re-runnable: every statement guards on existence.
CREATE TABLE IF NOT EXISTS fund_movements (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    fund_id BIGINT NOT NULL,
    movement_type VARCHAR(20) NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    movement_date DATE NOT NULL,
    funding_mode VARCHAR(12) NOT NULL DEFAULT 'VIRTUAL',
    transfer_id BIGINT NULL,
    expense_id BIGINT NULL,
    participant_id BIGINT NOT NULL,
    reason VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    replaces_movement_id BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_fund_movements_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_fund_movements_fund FOREIGN KEY (account_id, fund_id) REFERENCES funds (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_fund_movements_transfer FOREIGN KEY (account_id, transfer_id) REFERENCES account_transfers (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_fund_movements_expense FOREIGN KEY (account_id, expense_id) REFERENCES expenses (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_fund_movements_participant FOREIGN KEY (account_id, participant_id) REFERENCES account_participants (account_id, participant_id) ON DELETE RESTRICT,
    CONSTRAINT fk_fund_movements_replaces FOREIGN KEY (account_id, replaces_movement_id) REFERENCES fund_movements (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_fund_movements_type CHECK ((movement_type IN ('OPENING_BALANCE', 'CONTRIBUTION', 'WITHDRAWAL', 'UTILIZATION')) IS TRUE),
    CONSTRAINT chk_fund_movements_amount CHECK ((amount > 0 AND amount < 1000000000000000) IS TRUE),
    CONSTRAINT chk_fund_movements_mode CHECK ((funding_mode IN ('VIRTUAL', 'TRANSFERRED')) IS TRUE),
    CONSTRAINT chk_fund_movements_transfer CHECK (((funding_mode = 'TRANSFERRED' AND transfer_id IS NOT NULL AND movement_type = 'CONTRIBUTION')
                                                  OR (funding_mode = 'VIRTUAL' AND transfer_id IS NULL)) IS TRUE),
    CONSTRAINT chk_fund_movements_expense CHECK ((expense_id IS NULL OR movement_type = 'UTILIZATION') IS TRUE),
    CONSTRAINT chk_fund_movements_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_fund_movements_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_fund_movements_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL)
                                                OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_fund_movements_key ON fund_movements (account_id, fund_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_fund_movements_opening ON fund_movements (account_id, fund_id) WHERE movement_type = 'OPENING_BALANCE' AND status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_fund_movements_fund ON fund_movements (account_id, fund_id, status, movement_date);
CREATE INDEX IF NOT EXISTS idx_fund_movements_expense ON fund_movements (account_id, expense_id) WHERE expense_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_fund_movements_transfer ON fund_movements (account_id, transfer_id) WHERE transfer_id IS NOT NULL;

-- Movements are never rewritten: the economic columns are immutable and the only allowed change is ACTIVE -> CANCELLED (with reason) (never back).
CREATE OR REPLACE FUNCTION fund_movements_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'fund movements cannot be deleted, cancel them (trg_fund_movements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_fund_movements_immutable';
    END IF;
    IF (NEW.account_id, NEW.fund_id, NEW.movement_type, NEW.amount, NEW.movement_date, NEW.funding_mode, NEW.transfer_id, NEW.expense_id, NEW.participant_id, NEW.replaces_movement_id, NEW.idempotency_key, NEW.request_hash)
       IS DISTINCT FROM (OLD.account_id, OLD.fund_id, OLD.movement_type, OLD.amount, OLD.movement_date, OLD.funding_mode, OLD.transfer_id, OLD.expense_id, OLD.participant_id, OLD.replaces_movement_id, OLD.idempotency_key, OLD.request_hash)
       OR (OLD.status = 'CANCELLED' AND NEW.status <> 'CANCELLED') THEN
        RAISE EXCEPTION 'fund movements are immutable: only ACTIVE -> CANCELLED is allowed (trg_fund_movements_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_fund_movements_immutable';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_fund_movements_immutable ON fund_movements;
CREATE TRIGGER trg_fund_movements_immutable BEFORE UPDATE OR DELETE ON fund_movements FOR EACH ROW EXECUTE FUNCTION fund_movements_immutable();

-- Defensive backstop of the "balance never negative" rule (the application validates it first, under SELECT ... FOR UPDATE of the fund): a DEFERRED constraint trigger
-- re-checks, at COMMIT, that the cumulative balance at the end of EVERY date is >= 0 whenever a movement is inserted ACTIVE or a movement is cancelled. It locks the fund row
-- (FOR NO KEY UPDATE, the same row the application locks) so concurrent transactions serialise and the second one sees the first one's committed rows (READ COMMITTED).
-- Cost: one indexed scan of the movements of ONE fund per changed row.
CREATE OR REPLACE FUNCTION fund_movements_check_balance() RETURNS trigger AS $$
DECLARE
    bad RECORD;
BEGIN
    PERFORM 1 FROM funds WHERE account_id = NEW.account_id AND id = NEW.fund_id FOR NO KEY UPDATE;
    SELECT d.movement_date AS day, d.balance AS balance INTO bad FROM (
        SELECT movement_date, SUM(SUM(CASE WHEN movement_type IN ('OPENING_BALANCE', 'CONTRIBUTION') THEN amount ELSE -amount END)) OVER (ORDER BY movement_date) AS balance
        FROM fund_movements WHERE account_id = NEW.account_id AND fund_id = NEW.fund_id AND status = 'ACTIVE' GROUP BY movement_date) d
    WHERE d.balance < 0 ORDER BY d.movement_date LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'fund balance would be negative on % (balance %) (trg_fund_movements_balance)', bad.day, bad.balance USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_fund_movements_balance';
    END IF;
    RETURN NULL;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_fund_movements_balance_ins ON fund_movements;
CREATE CONSTRAINT TRIGGER trg_fund_movements_balance_ins AFTER INSERT ON fund_movements DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW WHEN (NEW.status = 'ACTIVE') EXECUTE FUNCTION fund_movements_check_balance();
DROP TRIGGER IF EXISTS trg_fund_movements_balance_upd ON fund_movements;
CREATE CONSTRAINT TRIGGER trg_fund_movements_balance_upd AFTER UPDATE OF status ON fund_movements DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status) EXECUTE FUNCTION fund_movements_check_balance();
