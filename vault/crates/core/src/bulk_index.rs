//! Optimize fresh and partially populated imports. Keep the full uniqueness constraint and
//! both time indexes live for reports. Build the origin-first index once,
//! before a delete-by-origin, a legacy writer, or the final bulk receipt.
use anyhow::Result;
use rusqlite::Connection;

pub(crate) fn pending(conn: &Connection) -> Result<bool> {
    Ok(conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type='index' AND name='idx_bulk_hr_identity')",
        [], |r| r.get(0),
    )?)
}

pub(crate) fn prepare(conn: &Connection, bulk: bool, count: usize, deleting: bool) -> Result<()> {
    let pending = pending(conn)?;
    if pending && (!bulk || deleting) {
        conn.execute_batch(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_raw_hr_samples_origin
             ON raw_hr_samples(ecosystem,origin_record_id,sample_time);
             DROP INDEX idx_bulk_hr_identity;",
        )?;
    } else if !pending && bulk && !deleting && count >= 1000 {
        // Bound the one-time swap for pre-upgrade vaults. Never start a
        // multi-million-row rebuild in response to an ordinary upload.
        let eligible: bool = conn.query_row(
            "SELECT NOT EXISTS(SELECT 1 FROM raw_hr_samples LIMIT 1 OFFSET 250000)",
            [],
            |r| r.get(0),
        )?;
        if eligible {
            // SQLite's ON CONFLICT matches the same set of key columns in
            // either order. Most historical pages touch adjacent times.
            conn.execute_batch(
                "CREATE UNIQUE INDEX idx_bulk_hr_identity
                ON raw_hr_samples(ecosystem,sample_time,origin_record_id);
                DROP INDEX idx_raw_hr_samples_origin;",
            )?;
        }
    }
    Ok(())
}
