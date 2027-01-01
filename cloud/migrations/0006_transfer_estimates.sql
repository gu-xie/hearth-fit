-- Optional, aggregate-only status for windowed imports. Old clients keep their count display.
ALTER TABLE transfer_progress ADD COLUMN phase TEXT CHECK(phase IN ('recent','history','samples','finishing','complete'));
ALTER TABLE transfer_progress ADD COLUMN percent INTEGER CHECK(percent BETWEEN 0 AND 100);
ALTER TABLE transfer_progress ADD COLUMN eta_seconds INTEGER CHECK(eta_seconds BETWEEN 0 AND 604800);
