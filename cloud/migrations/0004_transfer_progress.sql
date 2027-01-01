-- One aggregate counter per enrollment. No clinical information or daily breakdowns.
CREATE TABLE IF NOT EXISTS transfer_progress (
    enrollment_id TEXT PRIMARY KEY REFERENCES account_devices(id) ON DELETE CASCADE,
    completed INTEGER NOT NULL CHECK(completed >= 0),
    total INTEGER NOT NULL CHECK(total >= completed),
    finished INTEGER NOT NULL CHECK(finished IN (0, 1) AND (finished = 0 OR completed = total))
);
