-- Additive card settlement outflows. Historical closing operations are not backfilled.
CREATE TABLE IF NOT EXISTS card_settlements (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL REFERENCES accounts(id),
    financial_account_id BIGINT NOT NULL,
    payment_method_id BIGINT NOT NULL,
    settlement_date DATE NOT NULL,
    amount NUMERIC(19,2) NOT NULL CHECK (amount > 0),
    idempotency_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_card_settlements_idempotency UNIQUE (account_id, idempotency_key)
);
CREATE INDEX IF NOT EXISTS idx_card_settlements_account_date ON card_settlements(account_id, settlement_date);
CREATE OR REPLACE VIEW v_liquidity_movements_v2 AS
SELECT * FROM v_liquidity_movements
UNION ALL
SELECT account_id, financial_account_id, settlement_date, (-amount)::numeric(19,2),
       'CARD_SETTLEMENT'::text, id, NULL::bigint, payment_method_id
FROM card_settlements
WHERE status = 'ACTIVE';

-- Keep financial-flow consumers aligned with the bank outflow. This is a transfer-like
-- event: it has no consumption, income, debt, receivable or net-worth effect.
CREATE OR REPLACE VIEW v_financial_events_v4 AS
SELECT * FROM v_financial_events_v3
UNION ALL
SELECT account_id, ('CARD_SETTLEMENT:' || id || ':OUTFLOW')::text, settlement_date,
       'CARD_SETTLEMENT'::text, id, 'OUTFLOW'::text, 'TRANSFER'::text, 'TRANSFER'::text,
       NULL::bigint, payment_method_id, financial_account_id, 'LIQUIDITY'::text, TRUE,
       amount::numeric(19,2), 0::numeric(19,2), 0::numeric(19,2), (-amount)::numeric(19,2),
       0::numeric(19,2), 0::numeric(19,2), 0::numeric(19,2), 0::numeric(19,2), TRUE, 'CARD_SETTLEMENT'::text
FROM card_settlements
WHERE status = 'ACTIVE';
