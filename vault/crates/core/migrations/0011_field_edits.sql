-- Client edit time normalized to the vault clock, separate from commit time.
CREATE TABLE IF NOT EXISTS training_field_edits (
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    field_name TEXT NOT NULL,
    edited_at INTEGER NOT NULL,
    device_id TEXT NOT NULL,
    mutation_id TEXT NOT NULL,
    PRIMARY KEY (entity_type, entity_id, field_name)
);
