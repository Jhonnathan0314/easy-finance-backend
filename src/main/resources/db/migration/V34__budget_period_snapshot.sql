-- EF-07 (2/2): budgets keep the RESOLVED range of their period (immutable snapshot). The (year, month) key keeps its meaning (label = month of
-- closing) and UNIQUE (account_id, year, month) stays. Additive and re-runnable: columns are added only when missing, the backfill only touches rows
-- without a snapshot (existing budgets become calendar months: 56 rows in the real account, identical execution), constraints/trigger are guarded.
ALTER TABLE budgets ADD COLUMN IF NOT EXISTS period_type VARCHAR(20) NULL;
ALTER TABLE budgets ADD COLUMN IF NOT EXISTS period_start DATE NULL;
ALTER TABLE budgets ADD COLUMN IF NOT EXISTS period_end DATE NULL;

UPDATE budgets
SET period_type = 'CALENDAR_MONTH',
    period_start = make_date(year, month, 1),
    period_end = (make_date(year, month, 1) + INTERVAL '1 month' - INTERVAL '1 day')::date
WHERE period_type IS NULL OR period_start IS NULL OR period_end IS NULL;

ALTER TABLE budgets ALTER COLUMN period_type SET NOT NULL;
ALTER TABLE budgets ALTER COLUMN period_start SET NOT NULL;
ALTER TABLE budgets ALTER COLUMN period_end SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_budgets_period_type') THEN
        ALTER TABLE budgets ADD CONSTRAINT chk_budgets_period_type CHECK (period_type IN ('CALENDAR_MONTH', 'FINANCIAL_CYCLE'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_budgets_period_range') THEN
        ALTER TABLE budgets ADD CONSTRAINT chk_budgets_period_range CHECK (period_start <= period_end AND period_end - period_start <= 62);
    END IF;
END
$$;

CREATE INDEX IF NOT EXISTS idx_budgets_account_period ON budgets (account_id, period_start, period_end);

-- Rows inserted without a snapshot (legacy writers) get the calendar month of (year, month).
CREATE OR REPLACE FUNCTION budgets_default_period() RETURNS trigger AS $$
BEGIN
    IF NEW.period_type IS NULL THEN
        NEW.period_type := 'CALENDAR_MONTH';
    END IF;
    IF NEW.period_start IS NULL THEN
        NEW.period_start := make_date(NEW.year, NEW.month, 1);
    END IF;
    IF NEW.period_end IS NULL THEN
        NEW.period_end := (make_date(NEW.year, NEW.month, 1) + INTERVAL '1 month' - INTERVAL '1 day')::date;
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

-- Guard against double assignment: two budgets of the same account can never cover the same day. Serialised per account with an advisory
-- transaction lock (no extension needed; btree_gist is not required). A row with the same label is left to UNIQUE (account_id, year, month).
CREATE OR REPLACE FUNCTION budgets_period_no_overlap() RETURNS trigger AS $$
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('budgets_period:' || NEW.account_id::text, 0));
    IF EXISTS (
        SELECT 1 FROM budgets b
        WHERE b.account_id = NEW.account_id
          AND b.id IS DISTINCT FROM NEW.id
          AND NOT (b.year = NEW.year AND b.month = NEW.month)
          AND b.period_start <= NEW.period_end
          AND b.period_end >= NEW.period_start
    ) THEN
        RAISE EXCEPTION 'budget period overlaps an existing budget of the account (ex_budgets_account_period_no_overlap)'
            USING ERRCODE = 'exclusion_violation', CONSTRAINT = 'ex_budgets_account_period_no_overlap';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_budgets_default_period ON budgets;
CREATE TRIGGER trg_budgets_default_period BEFORE INSERT ON budgets
    FOR EACH ROW EXECUTE FUNCTION budgets_default_period();

DROP TRIGGER IF EXISTS trg_budgets_period_no_overlap ON budgets;
CREATE TRIGGER trg_budgets_period_no_overlap BEFORE INSERT OR UPDATE OF account_id, year, month, period_start, period_end ON budgets
    FOR EACH ROW EXECUTE FUNCTION budgets_period_no_overlap();
