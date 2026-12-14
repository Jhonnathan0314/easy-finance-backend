ALTER TABLE categories ADD COLUMN parent_category_id BIGINT NULL;

ALTER TABLE categories
    ADD CONSTRAINT fk_categories_account_parent
        FOREIGN KEY (account_id, parent_category_id)
        REFERENCES categories (account_id, id)
        ON DELETE RESTRICT;

ALTER TABLE categories
    ADD CONSTRAINT chk_categories_not_self_parent
        CHECK (parent_category_id IS NULL OR parent_category_id <> id);

CREATE INDEX idx_categories_account_parent_status
    ON categories (account_id, parent_category_id, status, type);

DROP INDEX uq_categories_active_account_type_name;

CREATE UNIQUE INDEX uq_categories_active_account_type_parent_name
    ON categories (account_id, type, COALESCE(parent_category_id, 0), normalized_name)
    WHERE status = 'ACTIVE';

ALTER TABLE sub_budgets ADD COLUMN category_scope VARCHAR(20) NOT NULL DEFAULT 'EXACT';
ALTER TABLE sub_budgets ADD CONSTRAINT chk_sub_budgets_category_scope
    CHECK (category_scope IN ('EXACT', 'DESCENDANTS'));

ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_operation;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_operation CHECK (operation IN (
    'CREATE_COUNTERPARTY','DEACTIVATE_COUNTERPARTY','REACTIVATE_COUNTERPARTY','CREATE_RECEIVABLE','CANCEL_RECEIVABLE',
    'REGISTER_MOVEMENT','CANCEL_MOVEMENT','REPLACE_MOVEMENT','REGISTER_TERMS','VOID_TERMS',
    'CREATE_EXPENSE','CREATE_INSTALLMENT_EXPENSE','DUPLICATE_EXPENSE','UPDATE_EXPENSE','CANCEL_EXPENSE',
    'CREATE_INCOME','DUPLICATE_INCOME','UPDATE_INCOME','CANCEL_INCOME','REGISTER_DEBT_PAYMENT','UPDATE_DEBT_PAYMENT',
    'CANCEL_DEBT_PAYMENT','CREATE_DEBT','CANCEL_DEBT','UPDATE_BUDGET','CREATE_CATEGORY','UPDATE_CATEGORY','DEACTIVATE_CATEGORY'));
ALTER TABLE receivable_idempotency_keys DROP CONSTRAINT IF EXISTS chk_receivable_idempotency_resource;
ALTER TABLE receivable_idempotency_keys ADD CONSTRAINT chk_receivable_idempotency_resource CHECK ((
    (resource_type IS NULL AND resource_id IS NULL) OR
    (resource_type IS NOT NULL AND resource_id IS NOT NULL AND resource_id > 0 AND resource_type IN (
      'COUNTERPARTY','RECEIVABLE','RECEIVABLE_MOVEMENT','RECEIVABLE_TERMS','EXPENSE','INCOME','DEBT_PAYMENT','DEBT','BUDGET','CATEGORY'))));
