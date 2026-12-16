-- Simplified cards: a credit-card payment method may be configured without a duplicated
-- financial account. Existing terms remain valid and keep their original configuration.
ALTER TABLE card_terms ADD COLUMN IF NOT EXISTS payment_method_id BIGINT NULL;

UPDATE card_terms t
SET payment_method_id = (
    SELECT l.payment_method_id
    FROM payment_method_account_links l
    WHERE l.account_id = t.account_id
      AND l.financial_account_id = t.financial_account_id
    ORDER BY CASE WHEN l.status = 'ACTIVE' THEN 0 ELSE 1 END,
             CASE WHEN l.effective_to IS NULL THEN 0 ELSE 1 END,
             l.effective_from DESC, l.id DESC
    LIMIT 1
)
WHERE t.payment_method_id IS NULL
  AND t.financial_account_id IS NOT NULL
  AND EXISTS (
      SELECT 1 FROM payment_method_account_links l
      WHERE l.account_id = t.account_id AND l.financial_account_id = t.financial_account_id
  );

ALTER TABLE card_terms ALTER COLUMN financial_account_id DROP NOT NULL;
ALTER TABLE card_terms DROP CONSTRAINT IF EXISTS fk_card_terms_financial_account;
ALTER TABLE card_terms
    ADD CONSTRAINT fk_card_terms_financial_account FOREIGN KEY (account_id, financial_account_id)
    REFERENCES financial_accounts (account_id, id) ON DELETE RESTRICT;
ALTER TABLE card_terms
    ADD CONSTRAINT fk_card_terms_payment_method FOREIGN KEY (account_id, payment_method_id)
    REFERENCES payment_methods (account_id, id) ON DELETE RESTRICT;
ALTER TABLE card_terms
    ADD CONSTRAINT chk_card_terms_identity CHECK ((financial_account_id IS NOT NULL OR payment_method_id IS NOT NULL) IS TRUE);

CREATE UNIQUE INDEX IF NOT EXISTS uq_card_terms_payment_method_open
    ON card_terms (account_id, payment_method_id)
    WHERE status = 'ACTIVE' AND effective_to IS NULL AND payment_method_id IS NOT NULL;

CREATE OR REPLACE FUNCTION card_terms_no_overlap() RETURNS trigger AS $$
BEGIN
    IF NEW.status = 'ACTIVE' THEN
        PERFORM pg_advisory_xact_lock(hashtextextended(
            'card_terms:' || NEW.account_id::text || ':' ||
            COALESCE('fa:' || NEW.financial_account_id::text, 'pm:' || NEW.payment_method_id::text), 0));
        IF EXISTS (
            SELECT 1 FROM card_terms t
            WHERE t.account_id = NEW.account_id
              AND t.status = 'ACTIVE'
              AND t.id IS DISTINCT FROM NEW.id
              AND ((NEW.financial_account_id IS NOT NULL AND t.financial_account_id = NEW.financial_account_id)
                   OR (NEW.payment_method_id IS NOT NULL AND t.payment_method_id = NEW.payment_method_id))
              AND t.effective_from <= COALESCE(NEW.effective_to, DATE '9999-12-31')
              AND COALESCE(t.effective_to, DATE '9999-12-31') >= NEW.effective_from
        ) THEN
            RAISE EXCEPTION 'card terms range overlaps another version of the card (ex_card_terms_no_overlap)'
                USING ERRCODE = 'exclusion_violation', CONSTRAINT = 'ex_card_terms_no_overlap';
        END IF;
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION card_terms_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'card terms cannot be deleted (trg_card_terms_immutable)' USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_terms_immutable';
    END IF;
    IF (NEW.account_id, NEW.financial_account_id, NEW.payment_method_id, NEW.effective_from, NEW.credit_limit, NEW.cut_rule, NEW.cut_day,
        NEW.due_rule, NEW.due_days, NEW.due_day, NEW.ea_rate, NEW.monthly_rate, NEW.default_rate, NEW.source, NEW.note,
        NEW.idempotency_key, NEW.request_hash)
       IS DISTINCT FROM (OLD.account_id, OLD.financial_account_id, OLD.payment_method_id, OLD.effective_from, OLD.credit_limit, OLD.cut_rule, OLD.cut_day,
        OLD.due_rule, OLD.due_days, OLD.due_day, OLD.ea_rate, OLD.monthly_rate, OLD.default_rate, OLD.source, OLD.note,
        OLD.idempotency_key, OLD.request_hash)
       OR (OLD.status = 'CANCELLED' AND NEW.status <> 'CANCELLED') THEN
        RAISE EXCEPTION 'card terms are immutable: only closing (effective_to) or cancelling is allowed (trg_card_terms_immutable)'
            USING ERRCODE = 'check_violation', CONSTRAINT = 'trg_card_terms_immutable';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;
