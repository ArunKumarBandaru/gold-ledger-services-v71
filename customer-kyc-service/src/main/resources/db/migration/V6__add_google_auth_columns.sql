-- Add Google OAuth / Sign-In columns to app_users
ALTER TABLE swarna_khata.app_users
ADD COLUMN IF NOT EXISTS email VARCHAR(180) UNIQUE,
ADD COLUMN IF NOT EXISTS google_sub VARCHAR(120) UNIQUE,
ADD COLUMN IF NOT EXISTS auth_provider VARCHAR(30) NOT NULL DEFAULT 'LOCAL';

-- Update default admin user with email placeholder if needed
UPDATE swarna_khata.app_users
SET auth_provider = 'LOCAL'
WHERE auth_provider IS NULL;
