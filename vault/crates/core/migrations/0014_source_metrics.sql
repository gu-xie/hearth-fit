-- Cardio backfill can populate or replace these metrics in the display row.
-- Keep the supplied total calories, mean and peak HR distinct from estimates.
-- Legacy rows have only the effective values until the next source edit.
ALTER TABLE raw_workouts ADD COLUMN source_metrics_known INTEGER NOT NULL DEFAULT 0;
ALTER TABLE raw_workouts ADD COLUMN source_total_kcal REAL;
ALTER TABLE raw_workouts ADD COLUMN source_avg_hr REAL;
ALTER TABLE raw_workouts ADD COLUMN source_max_hr REAL;

-- Rebuild only the affected triggers. Schema 13 may already have the
-- training marker on databases from the first replication build.
DROP TRIGGER v1_raw_workouts_INSERT;
DROP TRIGGER v1_raw_workouts_UPDATE;
DROP TRIGGER v1_raw_workouts_DELETE;
DROP TRIGGER IF EXISTS v1_vault_revision_state_INSERT;
DROP TRIGGER IF EXISTS v1_vault_revision_state_UPDATE;
DROP TRIGGER IF EXISTS v1_vault_revision_state_DELETE;
