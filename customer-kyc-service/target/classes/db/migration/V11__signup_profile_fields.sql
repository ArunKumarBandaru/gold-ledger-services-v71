-- Extra details collected at sign-up
ALTER TABLE swarna_khata.app_users ADD COLUMN IF NOT EXISTS place VARCHAR(120);
ALTER TABLE swarna_khata.app_users ADD COLUMN IF NOT EXISTS mobile_number VARCHAR(15);
ALTER TABLE swarna_khata.app_users ADD COLUMN IF NOT EXISTS zip_code VARCHAR(10);
