-- Create app_users table for multi-user authentication and hard-delete permission control
CREATE TABLE IF NOT EXISTS swarna_khata.app_users (
    user_id BIGSERIAL PRIMARY KEY,
    username VARCHAR(80) NOT NULL UNIQUE,
    password VARCHAR(150) NOT NULL,
    full_name VARCHAR(150) NOT NULL,
    role VARCHAR(30) NOT NULL DEFAULT 'STAFF' CHECK (role IN ('ADMIN', 'STAFF')),
    can_hard_delete BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITHOUT TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

-- Default admin user with full hard-delete permission (arun / arun)
INSERT INTO swarna_khata.app_users (username, password, full_name, role, can_hard_delete)
VALUES ('arun', 'arun', 'Arunkumar (Admin)', 'ADMIN', TRUE)
ON CONFLICT (username) DO NOTHING;

-- Sample staff user without hard-delete permission (staff / staff123)
INSERT INTO swarna_khata.app_users (username, password, full_name, role, can_hard_delete)
VALUES ('staff', 'staff123', 'Counter Staff', 'STAFF', FALSE)
ON CONFLICT (username) DO NOTHING;
