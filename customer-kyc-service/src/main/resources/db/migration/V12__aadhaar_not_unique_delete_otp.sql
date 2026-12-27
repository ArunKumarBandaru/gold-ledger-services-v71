-- Items are recorded per item, not per person: the same Aadhaar can appear on many customer records
DROP INDEX IF EXISTS swarna_khata.ux_customers_aadhaar_number;
CREATE INDEX IF NOT EXISTS idx_customers_aadhaar_number ON swarna_khata.customers (aadhaar_number);

-- Permanent delete is confirmed with an e-mailed code (stored hashed in token_hash) with a limited number of tries
ALTER TABLE swarna_khata.delete_requests ADD COLUMN IF NOT EXISTS attempts INTEGER NOT NULL DEFAULT 0;
