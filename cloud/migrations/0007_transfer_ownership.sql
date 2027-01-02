-- A legacy counter is a checkpoint, never proof of a running job. Do not
-- invent start/end timestamps or claim that an interrupted scan completed.
ALTER TABLE transfer_progress ADD COLUMN run_id TEXT;
ALTER TABLE transfer_progress ADD COLUMN state TEXT NOT NULL DEFAULT 'checkpoint'
  CHECK(state IN ('checkpoint','active','completed','cancelled','superseded','abandoned','error'));
ALTER TABLE transfer_progress ADD COLUMN updated_at TEXT;
ALTER TABLE transfer_progress ADD COLUMN end_reason TEXT
  CHECK(end_reason IN ('finished','cancelled','superseded','lost_owner','error'));
ALTER TABLE transfer_progress ADD COLUMN error_code TEXT
  CHECK((end_reason IS 'error') = (error_code IS NOT NULL));
UPDATE transfer_progress SET state='completed',end_reason='finished' WHERE finished=1;

-- Keep the previous explanation when a new pass replaces the single
-- aggregate. No counters, device names, credentials or exception strings.
CREATE TABLE transfer_endings (
  run_id TEXT PRIMARY KEY,
  enrollment_id TEXT NOT NULL REFERENCES account_devices(id) ON DELETE CASCADE,
  ended_at TEXT NOT NULL,
  reason TEXT NOT NULL CHECK(reason IN ('finished','cancelled','superseded','lost_owner','error')),
  error_code TEXT CHECK((reason='error') = (error_code IS NOT NULL))
);
CREATE TRIGGER archive_transfer_ending BEFORE UPDATE OF run_id ON transfer_progress
WHEN OLD.run_id IS NOT NULL AND OLD.run_id IS NOT NEW.run_id
BEGIN
  INSERT INTO transfer_endings(run_id,enrollment_id,ended_at,reason,error_code)
  VALUES(OLD.run_id, OLD.enrollment_id,
    CASE WHEN OLD.end_reason IS NULL THEN NEW.updated_at ELSE OLD.updated_at END,
    COALESCE(OLD.end_reason,'superseded'), OLD.error_code); END;
