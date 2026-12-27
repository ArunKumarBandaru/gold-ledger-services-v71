-- Add audit columns and audit log table for tracking create/update/hard-delete actions
ALTER TABLE swarna_khata.gold_loans
ADD COLUMN IF NOT EXISTS created_by VARCHAR(80),
ADD COLUMN IF NOT EXISTS updated_by VARCHAR(80),
ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITHOUT TIME ZONE;

CREATE TABLE IF NOT EXISTS swarna_khata.audit_logs (
    audit_id BIGSERIAL PRIMARY KEY,
    action_type VARCHAR(40) NOT NULL,
    entity_type VARCHAR(40) NOT NULL,
    entity_id BIGINT,
    performed_by VARCHAR(80) NOT NULL,
    details TEXT,
    performed_at TIMESTAMP WITHOUT TIME ZONE DEFAULT CURRENT_TIMESTAMP
);
