-- EF-12 (1/3): non-financial assets, their DECLARED valuations, versioned ownership and informative debt links. Additive: new tables only, no change to existing rows, no backfill.
-- An asset is NOT money: its value is never stored, it is the last ACTIVE valuation <= a date x the ownership percent in force on that date (views in V52). Improvements NEVER raise it.
-- Records are immutable: the only allowed change is ACTIVE -> CANCELLED with a reason (trigger below). Re-runnable: every statement guards on existence.
CREATE TABLE IF NOT EXISTS assets (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    normalized_name VARCHAR(150) NOT NULL,
    kind VARCHAR(30) NOT NULL,
    scope VARCHAR(20) NOT NULL,
    owner_participant_id BIGINT NULL,
    acquisition_date DATE NULL,
    acquisition_date_precision VARCHAR(10) NOT NULL DEFAULT 'UNKNOWN',
    declared_acquisition_cost NUMERIC(19, 2) NULL,
    state VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    notes VARCHAR(1000) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    updated_by BIGINT NULL,
    CONSTRAINT uq_assets_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_assets_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT fk_assets_owner FOREIGN KEY (account_id, owner_participant_id) REFERENCES account_participants (account_id, participant_id) ON DELETE RESTRICT,
    CONSTRAINT chk_assets_kind CHECK ((kind IN ('REAL_ESTATE', 'LAND', 'VEHICLE', 'MOVABLE', 'BUSINESS_INTEREST', 'OTHER')) IS TRUE),
    CONSTRAINT chk_assets_scope CHECK ((scope IN ('FAMILY', 'INDIVIDUAL')) IS TRUE),
    CONSTRAINT chk_assets_owner CHECK (((scope = 'FAMILY' AND owner_participant_id IS NULL) OR (scope = 'INDIVIDUAL' AND owner_participant_id IS NOT NULL)) IS TRUE),
    CONSTRAINT chk_assets_state CHECK ((state IN ('ACTIVE', 'DISPOSED', 'ARCHIVED')) IS TRUE),
    CONSTRAINT chk_assets_precision CHECK ((acquisition_date_precision IN ('EXACT', 'MONTH', 'UNKNOWN')) IS TRUE),
    CONSTRAINT chk_assets_acq_date CHECK (((acquisition_date_precision = 'UNKNOWN' AND acquisition_date IS NULL) OR (acquisition_date_precision <> 'UNKNOWN' AND acquisition_date IS NOT NULL)) IS TRUE),
    CONSTRAINT chk_assets_acq_cost CHECK ((declared_acquisition_cost IS NULL OR (declared_acquisition_cost >= 0 AND declared_acquisition_cost < 1000000000000000)) IS TRUE),
    CONSTRAINT chk_assets_name CHECK ((char_length(btrim(name)) > 0 AND char_length(btrim(normalized_name)) > 0) IS TRUE),
    CONSTRAINT chk_assets_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_assets_version CHECK ((version >= 0) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_assets_key ON assets (account_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_assets_live_name ON assets (account_id, normalized_name) WHERE state <> 'ARCHIVED';
CREATE INDEX IF NOT EXISTS idx_assets_account_state ON assets (account_id, state);

-- Ownership of the household in the asset, versioned by effective date (the percent of the household; the rest belongs to third parties). History uses the percent of ITS date.
CREATE TABLE IF NOT EXISTS asset_ownership_versions (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    asset_id BIGINT NOT NULL,
    effective_from DATE NOT NULL,
    percent NUMERIC(6, 3) NOT NULL,
    origin VARCHAR(20) NOT NULL DEFAULT 'INITIAL',
    disposal_id BIGINT NULL,
    reason VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    replaces_version_id BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_asset_ownership_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_asset_ownership_asset FOREIGN KEY (account_id, asset_id) REFERENCES assets (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_asset_ownership_replaces FOREIGN KEY (account_id, replaces_version_id) REFERENCES asset_ownership_versions (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_asset_ownership_percent CHECK ((percent >= 0 AND percent <= 100) IS TRUE),
    CONSTRAINT chk_asset_ownership_origin CHECK ((origin IN ('INITIAL', 'ADJUSTMENT', 'DISPOSAL')) IS TRUE),
    CONSTRAINT chk_asset_ownership_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_asset_ownership_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_asset_ownership_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_ownership_key ON asset_ownership_versions (account_id, asset_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_ownership_active_date ON asset_ownership_versions (account_id, asset_id, effective_from) WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_asset_ownership_asset ON asset_ownership_versions (account_id, asset_id, status, effective_from);

-- DECLARED valuations: the value of the WHOLE asset (100 %) at a date. Never extrapolated, interpolated or depreciated by the application.
CREATE TABLE IF NOT EXISTS asset_valuations (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    asset_id BIGINT NOT NULL,
    valuation_date DATE NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    method VARCHAR(30) NOT NULL,
    source_note VARCHAR(500) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    replaces_valuation_id BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_asset_valuations_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_asset_valuations_asset FOREIGN KEY (account_id, asset_id) REFERENCES assets (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_asset_valuations_replaces FOREIGN KEY (account_id, replaces_valuation_id) REFERENCES asset_valuations (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_asset_valuations_amount CHECK ((amount >= 0 AND amount < 1000000000000000) IS TRUE),
    CONSTRAINT chk_asset_valuations_method CHECK ((method IN ('PURCHASE_COST', 'APPRAISAL', 'COMMERCIAL_ESTIMATE', 'CADASTRAL', 'MARKET_REFERENCE', 'USER_DECLARED')) IS TRUE),
    CONSTRAINT chk_asset_valuations_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_asset_valuations_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_asset_valuations_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_valuations_key ON asset_valuations (account_id, asset_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_valuations_active_date ON asset_valuations (account_id, asset_id, valuation_date) WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_asset_valuations_asset ON asset_valuations (account_id, asset_id, status, valuation_date);

-- INFORMATIVE link asset <-> debt: it never adds or subtracts an amount (debts already count once in the financial position). A debt has at most one ACTIVE link.
CREATE TABLE IF NOT EXISTS asset_debt_links (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    asset_id BIGINT NOT NULL,
    debt_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    cancel_reason VARCHAR(500) NULL,
    cancelled_at TIMESTAMPTZ NULL,
    cancelled_by BIGINT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT NULL,
    CONSTRAINT uq_asset_debt_links_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_asset_debt_links_asset FOREIGN KEY (account_id, asset_id) REFERENCES assets (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_asset_debt_links_debt FOREIGN KEY (account_id, debt_id) REFERENCES debts (account_id, id) ON DELETE RESTRICT,
    CONSTRAINT chk_asset_debt_links_status CHECK ((status IN ('ACTIVE', 'CANCELLED')) IS TRUE),
    CONSTRAINT chk_asset_debt_links_key CHECK ((char_length(idempotency_key) BETWEEN 8 AND 100) IS TRUE),
    CONSTRAINT chk_asset_debt_links_cancel CHECK (((status = 'ACTIVE' AND cancelled_at IS NULL AND cancel_reason IS NULL) OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)) IS TRUE)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_debt_links_key ON asset_debt_links (account_id, asset_id, idempotency_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_debt_links_active_debt ON asset_debt_links (account_id, debt_id) WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_asset_debt_links_asset ON asset_debt_links (account_id, asset_id, status);

-- Generic immutability of EF-12 records: only ACTIVE -> CANCELLED (never back, never other columns); no deletes.
CREATE OR REPLACE FUNCTION asset_records_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION '% rows cannot be deleted, cancel them (trg_asset_records_immutable)', TG_TABLE_NAME USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_asset_records_immutable';
    END IF;
    IF (to_jsonb(NEW) - ARRAY['status', 'cancel_reason', 'cancelled_at', 'cancelled_by']) IS DISTINCT FROM (to_jsonb(OLD) - ARRAY['status', 'cancel_reason', 'cancelled_at', 'cancelled_by'])
       OR (OLD.status = 'CANCELLED' AND NEW.status <> 'CANCELLED') THEN
        RAISE EXCEPTION '% rows are immutable: only ACTIVE -> CANCELLED is allowed (trg_asset_records_immutable)', TG_TABLE_NAME USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_asset_records_immutable';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_asset_ownership_immutable ON asset_ownership_versions;
CREATE TRIGGER trg_asset_ownership_immutable BEFORE UPDATE OR DELETE ON asset_ownership_versions FOR EACH ROW EXECUTE FUNCTION asset_records_immutable();
DROP TRIGGER IF EXISTS trg_asset_valuations_immutable ON asset_valuations;
CREATE TRIGGER trg_asset_valuations_immutable BEFORE UPDATE OR DELETE ON asset_valuations FOR EACH ROW EXECUTE FUNCTION asset_records_immutable();
DROP TRIGGER IF EXISTS trg_asset_debt_links_immutable ON asset_debt_links;
CREATE TRIGGER trg_asset_debt_links_immutable BEFORE UPDATE OR DELETE ON asset_debt_links FOR EACH ROW EXECUTE FUNCTION asset_records_immutable();
