-- The referrer's Aadhaar number (optional); the name can be filled in from an existing customer with that number
ALTER TABLE swarna_khata.customers ADD COLUMN IF NOT EXISTS referral_aadhaar_number VARCHAR(12);
