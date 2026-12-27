-- Add settled_amount column for recording the actual final settlement amount paid by customer
ALTER TABLE swarna_khata.gold_loans
ADD COLUMN IF NOT EXISTS settled_amount NUMERIC(12, 2);
