-- A legacy counter is a checkpoint, never proof of a running job. Do not
-- invent start/end timestamps or claim that an interrupted scan completed.
ALTER TABLE transfer_progress ADD COLUMN run_id TEXT;
ALTER TABLE transfer_progress ADD COLUMN state TEXT NOT NULL DEFAULT 'checkpoint'
  CHECK(state IN ('checkpoint','active','completed','cancelled','superseded','abandoned'));
ALTER TABLE transfer_progress ADD COLUMN updated_at TEXT;
UPDATE transfer_progress SET state='completed' WHERE finished=1;
