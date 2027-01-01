-- Endpoint provenance columns are added conditionally by db.rs.
-- Keep night reports derived so corrections also refresh all dependent windows.
CREATE INDEX IF NOT EXISTS idx_sleep_hrv_time ON raw_hrv_samples(recorded_at_ms) WHERE is_deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sleep_vital_time ON raw_vital_samples(recorded_at_ms) WHERE is_deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sleep_hr_time ON raw_hr_samples(sample_time) WHERE is_deleted = 0;
