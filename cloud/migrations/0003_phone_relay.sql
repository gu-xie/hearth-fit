-- The Mac publishes only a digest of each scoped relay credential. Legacy
-- pairings have no account_devices row and can migrate on their first sync.
CREATE TABLE IF NOT EXISTS phone_routes (
    bearer_hash TEXT PRIMARY KEY,
    vault_id TEXT NOT NULL REFERENCES vaults(id) ON DELETE CASCADE,
    device_id TEXT NOT NULL,
    UNIQUE(vault_id, device_id)
);
CREATE INDEX IF NOT EXISTS enrollment_rate ON phone_approval_requests(user_id, created_at);
