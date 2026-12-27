-- ID proof, age and village are optional now: old gold entries may not have them
ALTER TABLE swarna_khata.customers ALTER COLUMN id_proof_type DROP NOT NULL;
ALTER TABLE swarna_khata.customers ALTER COLUMN id_proof_file_path DROP NOT NULL;
ALTER TABLE swarna_khata.customers ALTER COLUMN village_or_city DROP NOT NULL;
-- Aadhaar columns (optional, not unique) already exist from V10 / V13
ALTER TABLE swarna_khata.customers ADD COLUMN IF NOT EXISTS aadhaar_number VARCHAR(12);
ALTER TABLE swarna_khata.customers ADD COLUMN IF NOT EXISTS referral_aadhaar_number VARCHAR(12);
