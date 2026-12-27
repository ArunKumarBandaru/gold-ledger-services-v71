-- Random key used to sign login sessions (shared by both services, never exported in backups)
CREATE TABLE IF NOT EXISTS swarna_khata.app_secrets (
    name  VARCHAR(50)  PRIMARY KEY,
    value VARCHAR(200) NOT NULL
);
INSERT INTO swarna_khata.app_secrets (name, value)
VALUES ('session', gen_random_uuid()::text || gen_random_uuid()::text)
ON CONFLICT (name) DO NOTHING;
