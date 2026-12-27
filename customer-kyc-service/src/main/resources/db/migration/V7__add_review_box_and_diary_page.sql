-- Add review approval workflow, box/bag storage location (admin-only), and physical diary page number
ALTER TABLE swarna_khata.gold_loans
ADD COLUMN IF NOT EXISTS approval_status VARCHAR(30) NOT NULL DEFAULT 'APPROVED'
    CHECK (approval_status IN ('PENDING_REVIEW', 'APPROVED')),
ADD COLUMN IF NOT EXISTS reviewed_by VARCHAR(80),
ADD COLUMN IF NOT EXISTS reviewed_at TIMESTAMP WITHOUT TIME ZONE,
ADD COLUMN IF NOT EXISTS storage_box_or_bag VARCHAR(150),
ADD COLUMN IF NOT EXISTS diary_page_number VARCHAR(80);
