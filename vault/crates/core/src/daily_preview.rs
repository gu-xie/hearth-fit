//! Short-lived daily totals are a fallback while raw history is incomplete.
//! Never add them to samples, passive reconciliation or exports.
use crate::db::Database;
use anyhow::{ensure, Result};
use chrono::NaiveDate;
use rusqlite::params;
use serde::{Deserialize, Serialize};

#[derive(Deserialize, Serialize)]
pub struct DailyPreview {
    pub day: NaiveDate,
    pub metric: String,
    pub value: f64,
}

pub fn replace(db: &mut Database, device: &str, rows: &[DailyPreview]) -> Result<()> {
    ensure!(rows.len() <= 270, "too many days");
    let tx = db.conn_mut().transaction()?;
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS daily_import_preview(
        device TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
        day TEXT NOT NULL, metric TEXT NOT NULL, value REAL NOT NULL, expires INTEGER NOT NULL,
        PRIMARY KEY(device, day, metric))",
    )?;
    tx.execute(
        "DELETE FROM daily_import_preview WHERE device=?1 OR expires<=unixepoch()",
        [device],
    )?;
    {
        let mut stmt =
            tx.prepare("INSERT INTO daily_import_preview VALUES (?1,?2,?3,?4,unixepoch()+86400)")?;
        for row in rows {
            ensure!(
                matches!(
                    row.metric.as_str(),
                    "steps" | "distance" | "active_energy_burned"
                ) && row.value.is_finite()
                    && row.value >= 0.,
                "invalid daily metric"
            );
            stmt.execute(params![device, row.day, row.metric, row.value])?;
        }
    }
    super::canonical_triage::bump_revision_without_snapshot_change(
        &tx,
        &chrono::Utc::now().to_rfc3339(),
    )?;
    tx.commit()?;
    Ok(())
}

pub(crate) fn read(db: &Database, start: NaiveDate, end: NaiveDate) -> Result<Vec<DailyPreview>> {
    if !db.conn().query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='daily_import_preview')",
        [],
        |r| r.get::<_, bool>(0),
    )? {
        return Ok(vec![]);
    }
    let mut stmt = db.conn().prepare(
        "SELECT day, metric, value FROM daily_import_preview p
         JOIN devices d ON d.id=p.device WHERE d.revoked_at IS NULL AND day BETWEEN ?1 AND ?2
         AND expires>unixepoch() ORDER BY expires DESC, device",
    )?;
    let rows = stmt.query_map(params![start, end], |r| {
        Ok(DailyPreview {
            day: r.get(0)?,
            metric: r.get(1)?,
            value: r.get(2)?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::MasterKey;
    #[test]
    fn preview_is_atomic_expiring_and_scoped_to_active_devices() -> Result<()> {
        let mut db = Database::open_in_memory(&MasterKey::from_bytes([1; 32]))?;
        db.conn().execute_batch("INSERT INTO devices(id,ecosystem,device_tier,display_name,created_at) VALUES ('watch','ios','watch','Fixture','now')")?;
        let day = chrono::Utc::now().date_naive();
        let mut rows = vec![DailyPreview {
            day,
            metric: "steps".into(),
            value: 42.,
        }];
        replace(&mut db, "watch", &rows)?;
        rows[0].metric = "unsupported".into();
        assert!(replace(&mut db, "watch", &rows).is_err());
        assert_eq!(read(&db, day, day)?.len(), 1);
        db.conn()
            .execute_batch("UPDATE daily_import_preview SET expires=0")?;
        assert!(read(&db, day, day)?.is_empty());
        rows[0].metric = "distance".into();
        replace(&mut db, "watch", &rows)?;
        db.conn()
            .execute_batch("UPDATE devices SET revoked_at='now'")?;
        assert!(read(&db, day, day)?.is_empty());
        replace(&mut db, "watch", &[])?;
        Ok(())
    }
}
