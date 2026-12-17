-- EF-12: one debt may be allocated across several assets. Existing links keep 100%.
ALTER TABLE asset_debt_links
    ADD COLUMN IF NOT EXISTS allocation_percent NUMERIC(12, 9) NOT NULL DEFAULT 100;

ALTER TABLE asset_debt_links
    DROP CONSTRAINT IF EXISTS chk_asset_debt_links_allocation_percent;
ALTER TABLE asset_debt_links
    ADD CONSTRAINT chk_asset_debt_links_allocation_percent
        CHECK (allocation_percent > 0 AND allocation_percent <= 100);

DROP INDEX IF EXISTS uq_asset_debt_links_active_debt;
CREATE UNIQUE INDEX IF NOT EXISTS uq_asset_debt_links_active_asset_debt
    ON asset_debt_links (account_id, asset_id, debt_id)
    WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_asset_debt_links_debt_allocation
    ON asset_debt_links (account_id, debt_id, status);
