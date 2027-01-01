-- Only the latest successful phone relay contact, scoped to this enrollment.
ALTER TABLE account_devices ADD COLUMN last_seen_at TEXT;
