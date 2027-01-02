-- A legacy POST has no socket ID. Fence a heartbeat against a concurrent
-- report even when both the counters and the millisecond timestamp repeat.
ALTER TABLE transfer_progress ADD COLUMN report_revision INTEGER NOT NULL DEFAULT 0;

-- A previous Worker can still accept reports during rollout. Its UPSERT
-- lacks the increment. Current writers advance it inline in one write.
CREATE TRIGGER advance_old_report_revision AFTER UPDATE OF completed ON transfer_progress
WHEN NEW.report_revision = OLD.report_revision
BEGIN
  UPDATE transfer_progress SET report_revision=OLD.report_revision+1
  WHERE enrollment_id=OLD.enrollment_id; END;

-- 0007 archives socket runs. Give an outcome without a run ID an archive
-- key only when displaced, never an invented live owner. For old finished
-- receipts with no timestamp, record when the outcome was first archived.
CREATE TRIGGER archive_checkpoint_ending BEFORE UPDATE OF run_id ON transfer_progress
WHEN OLD.run_id IS NULL AND (NEW.run_id IS NOT NULL OR
    (OLD.end_reason IS NOT NULL AND NEW.end_reason IS NOT OLD.end_reason))
BEGIN
  INSERT INTO transfer_endings(run_id,enrollment_id,ended_at,reason,error_code)
  VALUES('legacy:' || lower(hex(randomblob(16))), OLD.enrollment_id,
    CASE WHEN OLD.end_reason IS NULL THEN NEW.updated_at ELSE COALESCE(OLD.updated_at, NEW.updated_at) END,
    COALESCE(OLD.end_reason,'superseded'), OLD.error_code); END;

-- Revoked enrollments are absent from all subsequent heartbeat rosters.
-- Cover prior revocations and close future ones in the revoking transaction.
UPDATE transfer_progress SET state='superseded', end_reason='superseded',
    updated_at=strftime('%Y-%m-%dT%H:%M:%fZ','now'), eta_seconds=NULL
WHERE finished=0 AND end_reason IS NULL AND enrollment_id IN
    (SELECT id FROM account_devices WHERE revoked_at IS NOT NULL);

CREATE TRIGGER end_revoked_transfer AFTER UPDATE OF revoked_at ON account_devices
WHEN OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL
BEGIN
  UPDATE transfer_progress SET state='superseded', end_reason='superseded',
      updated_at=NEW.revoked_at, eta_seconds=NULL
  WHERE enrollment_id=NEW.id AND finished=0 AND end_reason IS NULL; END;

-- A replacement credential must not inherit a checkpoint from the old route.
CREATE TRIGGER end_replaced_transfer AFTER UPDATE OF bearer_hash ON phone_routes
WHEN OLD.bearer_hash <> NEW.bearer_hash
BEGIN
  UPDATE transfer_progress SET state='superseded', end_reason='superseded',
      updated_at=strftime('%Y-%m-%dT%H:%M:%fZ','now'), eta_seconds=NULL
  WHERE finished=0 AND end_reason IS NULL AND enrollment_id IN
      (SELECT id FROM account_devices WHERE vault_id=OLD.vault_id AND device_id=OLD.device_id); END;
