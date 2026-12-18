-- Importaciones unificadas (6 tipos): lotes genéricos con vista previa persistida y confirmación idempotente.
-- Migración ADITIVA: solo tablas/índices nuevos. Las tablas históricas expense_import_batches / expense_import_rows (V13/V14/V18) NO se tocan
-- ni se borran (sus filas confirmadas conservan FK a gastos y deudas); la aplicación deja de escribir en ellas.
-- file_bytes guarda el archivo del lote en PREVIEW para volver a analizarlo en el confirm; se anula al confirmar o expirar.
CREATE TABLE IF NOT EXISTS import_batches (
    id BIGSERIAL PRIMARY KEY,
    account_id BIGINT NOT NULL,
    import_type VARCHAR(30) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    file_sha256 VARCHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL,
    file_bytes BYTEA NULL,
    created_by BIGINT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ NULL,
    confirmed_at TIMESTAMPTZ NULL,
    confirmed_by BIGINT NULL,
    idempotency_key VARCHAR(100) NULL,
    request_hash VARCHAR(64) NULL,
    total_rows INTEGER NOT NULL DEFAULT 0,
    valid_rows INTEGER NOT NULL DEFAULT 0,
    invalid_rows INTEGER NOT NULL DEFAULT 0,
    possible_duplicate_rows INTEGER NOT NULL DEFAULT 0,
    preview_rows JSONB NULL,
    result JSONB NULL,
    CONSTRAINT uq_import_batches_account_id_id UNIQUE (account_id, id),
    CONSTRAINT fk_import_batches_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE RESTRICT,
    CONSTRAINT chk_import_batches_type CHECK (import_type IN ('EXPENSES', 'INCOMES', 'DEBTS', 'BUDGETS', 'CATEGORIES', 'PAYMENT_METHODS')),
    CONSTRAINT chk_import_batches_status CHECK (status IN ('PREVIEW', 'CONFIRMED', 'EXPIRED')),
    CONSTRAINT chk_import_batches_sha256 CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_import_batches_counts CHECK (total_rows >= 0 AND valid_rows >= 0 AND invalid_rows >= 0 AND possible_duplicate_rows >= 0 AND total_rows = valid_rows + invalid_rows),
    CONSTRAINT chk_import_batches_file_size CHECK (file_bytes IS NULL OR octet_length(file_bytes) <= 26214400),
    CONSTRAINT chk_import_batches_preview_has_file CHECK (status <> 'PREVIEW' OR file_bytes IS NOT NULL),
    CONSTRAINT chk_import_batches_confirmed CHECK ((status = 'CONFIRMED') = (confirmed_at IS NOT NULL)),
    CONSTRAINT chk_import_batches_idempotency_key CHECK (idempotency_key IS NULL OR char_length(idempotency_key) BETWEEN 1 AND 100)
);

-- Un mismo archivo (hash) solo puede estar CONFIRMED una vez por cuenta y tipo.
CREATE UNIQUE INDEX IF NOT EXISTS uq_import_batches_confirmed_file ON import_batches (account_id, import_type, file_sha256) WHERE status = 'CONFIRMED';
-- Una clave de idempotencia identifica a un único lote dentro de la cuenta.
CREATE UNIQUE INDEX IF NOT EXISTS uq_import_batches_idempotency ON import_batches (account_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_import_batches_account_type_status ON import_batches (account_id, import_type, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_import_batches_account_hash ON import_batches (account_id, import_type, file_sha256);
CREATE INDEX IF NOT EXISTS idx_import_batches_preview_expiry ON import_batches (expires_at) WHERE status = 'PREVIEW';
CREATE INDEX IF NOT EXISTS idx_import_batches_expired ON import_batches (created_at) WHERE status = 'EXPIRED';
