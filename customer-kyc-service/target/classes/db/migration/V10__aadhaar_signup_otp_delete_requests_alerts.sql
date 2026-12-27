-- 1. Aadhaar number on the customer (12 digits, checked by the application; unique when present)
ALTER TABLE swarna_khata.customers
    ADD COLUMN IF NOT EXISTS aadhaar_number VARCHAR(12);
CREATE UNIQUE INDEX IF NOT EXISTS ux_customers_aadhaar_number
    ON swarna_khata.customers (aadhaar_number) WHERE aadhaar_number IS NOT NULL;

-- 2. Self sign-up: new users wait for admin approval. Existing users stay ACTIVE.
ALTER TABLE swarna_khata.app_users
    ADD COLUMN IF NOT EXISTS account_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE'
        CHECK (account_status IN ('PENDING_APPROVAL', 'ACTIVE', 'DISABLED')),
    ADD COLUMN IF NOT EXISTS email_verified BOOLEAN NOT NULL DEFAULT FALSE;
CREATE UNIQUE INDEX IF NOT EXISTS ux_app_users_email_lower
    ON swarna_khata.app_users (lower(email)) WHERE email IS NOT NULL;

-- 3. One-time passcodes sent by email (sign-up check and OTP login). Only a hash is stored.
CREATE TABLE IF NOT EXISTS swarna_khata.email_otps (
    otp_id      BIGSERIAL PRIMARY KEY,
    email       VARCHAR(180) NOT NULL,
    purpose     VARCHAR(20)  NOT NULL CHECK (purpose IN ('SIGNUP', 'LOGIN')),
    otp_hash    VARCHAR(100) NOT NULL,
    expires_at  TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    attempts    INTEGER NOT NULL DEFAULT 0,
    consumed    BOOLEAN NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_email_otps_lookup
    ON swarna_khata.email_otps (lower(email), purpose, created_at DESC);

-- 4. Permanent delete needs an admin's approval first
CREATE TABLE IF NOT EXISTS swarna_khata.delete_requests (
    request_id        BIGSERIAL PRIMARY KEY,
    loan_id           BIGINT NOT NULL,
    customer_id       BIGINT,
    summary           TEXT,
    requested_by      VARCHAR(80) NOT NULL,
    requested_at      TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    status            VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED')),
    decided_by        VARCHAR(120),
    decided_at        TIMESTAMP WITHOUT TIME ZONE,
    token_hash        VARCHAR(100),
    token_expires_at  TIMESTAMP WITHOUT TIME ZONE
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_delete_requests_one_pending
    ON swarna_khata.delete_requests (loan_id) WHERE status = 'PENDING';

-- 5. Remember which e-mail alerts were already sent, so each one is sent once
ALTER TABLE swarna_khata.gold_loans
    ADD COLUMN IF NOT EXISTS one_year_alert_sent_at TIMESTAMP WITHOUT TIME ZONE,
    ADD COLUMN IF NOT EXISTS amount_alert_sent_at   TIMESTAMP WITHOUT TIME ZONE;
