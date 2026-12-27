-- Add interest_type column for Yearly Compound / Simple interest
ALTER TABLE swarna_khata.gold_loans
ADD COLUMN IF NOT EXISTS interest_type VARCHAR(30) NOT NULL DEFAULT 'COMPOUND_YEARLY'
CHECK (interest_type IN ('SIMPLE', 'COMPOUND_YEARLY'));

-- Create partial_payments table for tracking partial repayments
CREATE TABLE IF NOT EXISTS swarna_khata.partial_payments (
    payment_id BIGSERIAL PRIMARY KEY,
    loan_id BIGINT NOT NULL,
    paid_amount NUMERIC(12, 2) NOT NULL CHECK (paid_amount > 0),
    payment_date DATE NOT NULL,
    notes VARCHAR(255),
    CONSTRAINT fk_partial_payments_loan
        FOREIGN KEY (loan_id)
        REFERENCES swarna_khata.gold_loans (loan_id)
        ON DELETE CASCADE
);
