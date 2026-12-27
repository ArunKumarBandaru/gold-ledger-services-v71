CREATE SCHEMA IF NOT EXISTS swarna_khata;

CREATE TABLE IF NOT EXISTS swarna_khata.customers (
    customer_id BIGSERIAL PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    age INTEGER CHECK (age > 0 AND age < 120),
    village_or_city VARCHAR(150) NOT NULL,
    phone_number VARCHAR(20),
    referral_name VARCHAR(150),
    default_interest_rate_monthly NUMERIC(5, 2) NOT NULL DEFAULT 2.00,
    id_proof_type VARCHAR(30) NOT NULL CHECK (id_proof_type IN ('AADHAAR', 'VOTER_ID', 'OTHER')),
    id_proof_file_path TEXT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITHOUT TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS swarna_khata.gold_loans (
    loan_id BIGSERIAL PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    gold_description VARCHAR(255),
    gold_image_file_path TEXT,
    gold_weight_grams NUMERIC(10, 3) NOT NULL,
    gold_rate_per_gram NUMERIC(10, 2) NOT NULL,
    half_weight_valuation NUMERIC(12, 2) NOT NULL,
    principal_amount NUMERIC(12, 2) NOT NULL,
    money_given_by VARCHAR(150),
    interest_rate_monthly NUMERIC(5, 2) NOT NULL DEFAULT 2.00,
    money_given_date DATE NOT NULL,
    gold_taking_back_date DATE,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CLOSED')),
    CONSTRAINT fk_gold_loans_customer
        FOREIGN KEY (customer_id)
        REFERENCES swarna_khata.customers (customer_id)
        ON DELETE RESTRICT
);

CREATE INDEX IF NOT EXISTS idx_gold_loans_money_given_year
    ON swarna_khata.gold_loans (EXTRACT(YEAR FROM money_given_date));

CREATE INDEX IF NOT EXISTS idx_gold_loans_customer_id
    ON swarna_khata.gold_loans (customer_id);
