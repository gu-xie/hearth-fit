-- A single transactional sequence for local sample keys. Existing IDs,
-- the source uniqueness constraints and historical rows remain untouched.
CREATE TABLE sample_key_sequence (
    singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
    last_key INTEGER NOT NULL CHECK (last_key >= 0)
);
INSERT INTO sample_key_sequence VALUES (1, 0);
