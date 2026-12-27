-- Adds the rows in schema "incoming" (copied from the other computer's backup)
-- to the live data. Nothing existing is deleted or changed. Runs as ONE transaction.

CREATE TEMP TABLE cmap (old_id bigint PRIMARY KEY, new_id bigint NOT NULL, is_new boolean NOT NULL);
CREATE TEMP TABLE lmap (old_id bigint PRIMARY KEY, new_id bigint NOT NULL, is_new boolean NOT NULL);

-- 1. Customers: the customer name is unique, so an incoming customer with the same name (ignoring case and spaces) is the same person and is reused.
INSERT INTO cmap
SELECT i.customer_id, m.customer_id, false
FROM incoming.customers i
JOIN LATERAL (
    SELECT c.customer_id FROM swarna_khata.customers c
    WHERE lower(trim(c.name)) = lower(trim(i.name))
    ORDER BY c.customer_id LIMIT 1
) m ON true;

INSERT INTO cmap
SELECT i.customer_id, nextval(pg_get_serial_sequence('swarna_khata.customers', 'customer_id')), true
FROM incoming.customers i
WHERE i.customer_id NOT IN (SELECT old_id FROM cmap);

INSERT INTO swarna_khata.customers
    (customer_id, name, age, village_or_city, phone_number, referral_name,
     default_interest_rate_monthly, id_proof_type, id_proof_file_path, aadhaar_number, referral_aadhaar_number, active, created_at)
SELECT m.new_id, i.name, i.age, i.village_or_city, i.phone_number, i.referral_name,
       i.default_interest_rate_monthly, i.id_proof_type,
       i.id_proof_file_path, to_jsonb(i)->>'aadhaar_number', to_jsonb(i)->>'referral_aadhaar_number', i.active, i.created_at
FROM incoming.customers i JOIN cmap m ON m.old_id = i.customer_id
WHERE m.is_new;

-- 2. Gold loans: a loan already present (same customer, date, amount, weight, created time) is skipped.
INSERT INTO lmap
SELECT l.loan_id, e.loan_id, false
FROM incoming.gold_loans l
JOIN cmap c ON c.old_id = l.customer_id
JOIN LATERAL (
    SELECT g.loan_id FROM swarna_khata.gold_loans g
    WHERE g.customer_id = c.new_id
      AND g.money_given_date = l.money_given_date
      AND g.principal_amount = l.principal_amount
      AND g.gold_weight_grams = l.gold_weight_grams
      AND g.created_at IS NOT DISTINCT FROM l.created_at
    ORDER BY g.loan_id LIMIT 1
) e ON true;

INSERT INTO lmap
SELECT l.loan_id, nextval(pg_get_serial_sequence('swarna_khata.gold_loans', 'loan_id')), true
FROM incoming.gold_loans l
WHERE l.loan_id NOT IN (SELECT old_id FROM lmap);

INSERT INTO swarna_khata.gold_loans
    (loan_id, customer_id, gold_description, gold_image_file_path, gold_weight_grams, gold_rate_per_gram,
     half_weight_valuation, principal_amount, money_given_by, interest_rate_monthly, money_given_date,
     gold_taking_back_date, status, interest_type, settled_amount, created_by, updated_by, updated_at,
     approval_status, reviewed_by, reviewed_at, storage_box_or_bag, diary_page_number, created_at)
SELECT m.new_id, c.new_id, l.gold_description, l.gold_image_file_path, l.gold_weight_grams, l.gold_rate_per_gram,
       l.half_weight_valuation, l.principal_amount, l.money_given_by, l.interest_rate_monthly, l.money_given_date,
       l.gold_taking_back_date, l.status, l.interest_type, l.settled_amount, l.created_by, l.updated_by, l.updated_at,
       l.approval_status, l.reviewed_by, l.reviewed_at, l.storage_box_or_bag, l.diary_page_number, l.created_at
FROM incoming.gold_loans l
JOIN lmap m ON m.old_id = l.loan_id
JOIN cmap c ON c.old_id = l.customer_id
WHERE m.is_new;

-- 3. Partial payments of the newly added loans.
INSERT INTO swarna_khata.partial_payments (loan_id, paid_amount, payment_date, notes)
SELECT m.new_id, p.paid_amount, p.payment_date, p.notes
FROM incoming.partial_payments p JOIN lmap m ON m.old_id = p.loan_id
WHERE m.is_new;

-- 4. Audit trail (skip rows that are already there). Loan ids are renumbered; a deleted loan has no id any more.
INSERT INTO swarna_khata.audit_logs (action_type, entity_type, entity_id, performed_by, details, performed_at)
SELECT a.action_type, a.entity_type,
       CASE WHEN a.entity_type = 'GOLD_LOAN' THEN (SELECT lm.new_id FROM lmap lm WHERE lm.old_id = a.entity_id)
            ELSE a.entity_id END,
       a.performed_by, a.details, a.performed_at
FROM incoming.audit_logs a
WHERE NOT EXISTS (
    SELECT 1 FROM swarna_khata.audit_logs x
    WHERE x.action_type = a.action_type AND x.entity_type = a.entity_type
      AND x.performed_by = a.performed_by AND x.performed_at IS NOT DISTINCT FROM a.performed_at
      AND x.details IS NOT DISTINCT FROM a.details);

-- 5. User logins that do not exist here yet.
INSERT INTO swarna_khata.app_users (username, password, full_name, role, can_hard_delete, created_at)
SELECT u.username, u.password, u.full_name, u.role, u.can_hard_delete, u.created_at
FROM incoming.app_users u
WHERE NOT EXISTS (SELECT 1 FROM swarna_khata.app_users a WHERE lower(a.username) = lower(u.username));

-- Summary
SELECT 'Customers added:        ' || count(*) FILTER (WHERE is_new)     AS result FROM cmap
UNION ALL SELECT 'Customers already here: ' || count(*) FILTER (WHERE NOT is_new) FROM cmap
UNION ALL SELECT 'Loans added:            ' || count(*) FILTER (WHERE is_new)     FROM lmap
UNION ALL SELECT 'Loans already here:     ' || count(*) FILTER (WHERE NOT is_new) FROM lmap;
