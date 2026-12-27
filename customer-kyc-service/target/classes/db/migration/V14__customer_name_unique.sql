-- The customer name is the business key: it must be unique (ignoring upper/lower case and extra spaces).
-- The index is created only when the existing data has no duplicate names; otherwise it is skipped (with a notice)
-- and the application still refuses new duplicates. Fix the duplicates, then run the CREATE UNIQUE INDEX below by hand.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM swarna_khata.customers GROUP BY lower(btrim(name)) HAVING count(*) > 1) THEN
        RAISE NOTICE 'Duplicate customer names exist - unique index on customer name NOT created yet';
    ELSE
        CREATE UNIQUE INDEX IF NOT EXISTS ux_customers_name_lower ON swarna_khata.customers (lower(btrim(name)));
    END IF;
END
$$;
