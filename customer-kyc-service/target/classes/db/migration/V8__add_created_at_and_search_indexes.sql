-- Track exact creation timestamp for each gold pledge and optimize yearly/daily searches
ALTER TABLE swarna_khata.gold_loans
ADD COLUMN IF NOT EXISTS created_at TIMESTAMP WITHOUT TIME ZONE DEFAULT CURRENT_TIMESTAMP;

-- Backfill existing records using money_given_date if created_at is null
UPDATE swarna_khata.gold_loans
SET created_at = money_given_date::timestamp
WHERE created_at IS NULL;

-- Sargable B-Tree indexes for fast range-based yearly and daily searches
CREATE INDEX IF NOT EXISTS idx_gold_loans_money_given_date
    ON swarna_khata.gold_loans (money_given_date DESC);

CREATE INDEX IF NOT EXISTS idx_gold_loans_created_at
    ON swarna_khata.gold_loans (created_at DESC);
