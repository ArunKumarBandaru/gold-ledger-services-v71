-- Tables that the KYC service normally owns; the loan service only reads them.
CREATE SCHEMA IF NOT EXISTS swarna_khata;
CREATE TABLE IF NOT EXISTS swarna_khata.app_secrets (name VARCHAR(50) PRIMARY KEY, value TEXT NOT NULL);
INSERT INTO swarna_khata.app_secrets (name, value) VALUES ('session', 'test-session-secret-0123456789abcdef') ON CONFLICT (name) DO NOTHING;
CREATE TABLE IF NOT EXISTS swarna_khata.customers (
    customer_id BIGSERIAL PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    village_or_city VARCHAR(255),
    phone_number VARCHAR(50)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_test_customers_name ON swarna_khata.customers (lower(btrim(name)));
CREATE TABLE IF NOT EXISTS swarna_khata.app_users (
    user_id BIGSERIAL PRIMARY KEY,
    username VARCHAR(100),
    email VARCHAR(255),
    role VARCHAR(20)
);
