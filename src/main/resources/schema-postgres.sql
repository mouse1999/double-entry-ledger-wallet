-- ============================================================
-- Double-Entry Ledger — PostgreSQL Production Schema
-- ============================================================
-- Swap H2 for this when deploying.
-- Update application.properties datasource accordingly.

CREATE TABLE accounts (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    code        VARCHAR(100) NOT NULL UNIQUE,
    name        VARCHAR(255) NOT NULL,
    type        VARCHAR(20)  NOT NULL
                  CHECK (type IN ('ASSET','LIABILITY','EQUITY','REVENUE','EXPENSE')),
    currency    CHAR(3)      NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    closed_at   TIMESTAMPTZ
);

CREATE INDEX idx_account_code ON accounts(code);
CREATE INDEX idx_account_type ON accounts(type);

CREATE TABLE journal_entries (
    id                UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    description       VARCHAR(500) NOT NULL,
    reference_id      VARCHAR(255) UNIQUE,
    status            VARCHAR(10)  NOT NULL DEFAULT 'DRAFT'
                        CHECK (status IN ('DRAFT','POSTED','REVERSED')),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    posted_at         TIMESTAMPTZ,
    reverses_entry_id UUID REFERENCES journal_entries(id)
);

CREATE INDEX idx_je_reference ON journal_entries(reference_id);
CREATE INDEX idx_je_posted_at ON journal_entries(posted_at) WHERE status = 'POSTED';

-- APPEND-ONLY: never UPDATE or DELETE rows in this table.
CREATE TABLE ledger_entries (
    id               UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    journal_entry_id UUID           NOT NULL REFERENCES journal_entries(id),
    account_id       UUID           NOT NULL REFERENCES accounts(id),
    side             CHAR(6)        NOT NULL CHECK (side IN ('DEBIT','CREDIT')),
    amount           NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    currency         CHAR(3)        NOT NULL
);

CREATE INDEX idx_le_account ON ledger_entries(account_id);
CREATE INDEX idx_le_journal ON ledger_entries(journal_entry_id);

-- Immutability triggers
CREATE OR REPLACE FUNCTION prevent_ledger_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Ledger entries are immutable — INSERT only.';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER no_update_ledger
    BEFORE UPDATE ON ledger_entries FOR EACH ROW
    EXECUTE FUNCTION prevent_ledger_mutation();

CREATE TRIGGER no_delete_ledger
    BEFORE DELETE ON ledger_entries FOR EACH ROW
    EXECUTE FUNCTION prevent_ledger_mutation();

-- Convenience views
CREATE OR REPLACE VIEW account_balances AS
SELECT
    a.id, a.code, a.name, a.type, a.currency,
    COALESCE(SUM(CASE WHEN le.side='DEBIT'  THEN le.amount ELSE 0 END), 0) AS total_debits,
    COALESCE(SUM(CASE WHEN le.side='CREDIT' THEN le.amount ELSE 0 END), 0) AS total_credits,
    CASE a.type
        WHEN 'ASSET'   THEN COALESCE(SUM(CASE WHEN le.side='DEBIT'  THEN le.amount ELSE -le.amount END), 0)
        WHEN 'EXPENSE' THEN COALESCE(SUM(CASE WHEN le.side='DEBIT'  THEN le.amount ELSE -le.amount END), 0)
        ELSE                COALESCE(SUM(CASE WHEN le.side='CREDIT' THEN le.amount ELSE -le.amount END), 0)
    END AS balance
FROM accounts a
LEFT JOIN ledger_entries le ON le.account_id = a.id
LEFT JOIN journal_entries je ON je.id = le.journal_entry_id AND je.status = 'POSTED'
GROUP BY a.id, a.code, a.name, a.type, a.currency;

CREATE OR REPLACE VIEW trial_balance AS
SELECT currency,
       SUM(total_debits)  AS total_debits,
       SUM(total_credits) AS total_credits,
       SUM(total_debits) - SUM(total_credits) AS imbalance
FROM account_balances
GROUP BY currency;
