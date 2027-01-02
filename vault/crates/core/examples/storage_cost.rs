//! Reproduce the storage comparison without opening the user's vault.
//! Run with cargo run -p pulsebridge-core --example storage_cost.
use anyhow::{ensure, Result};
use pulsebridge_core::{
    canonical_triage::{ingest_canonical_health_batch, CanonicalHealthIngestRequest},
    db::{Database, MasterKey},
};
use rusqlite::params;
use serde_json::json;

fn size(db: &Database) -> Result<i64> {
    Ok(db.conn().query_row(
        "SELECT page_count * page_size FROM pragma_page_count,pragma_page_size",
        [],
        |r| r.get(0),
    )?)
}

fn layout(db: &Database, table: &str) -> Result<()> {
    let mut stmt=db.conn().prepare("SELECT name,sum(pgsize),sum(payload),sum(unused) FROM dbstat
        WHERE name IN (SELECT name FROM sqlite_master WHERE tbl_name=?1) GROUP BY name ORDER BY name")?;
    let mut rows = stmt.query([table])?;
    while let Some(row) = rows.next()? {
        println!(
            "{} allocated {} payload {} unused {}",
            row.get::<_, String>(0)?,
            row.get::<_, i64>(1)?,
            row.get::<_, i64>(2)?,
            row.get::<_, i64>(3)?
        );
    }
    Ok(())
}

fn samples(family: &str, initial: i64, archive: i64) -> Result<()> {
    let dir = tempfile::tempdir()?;
    let mut db = Database::open_file_up_to_version(
        &dir.path().join("samples.db"),
        &MasterKey::from_bytes([9; 32]),
        initial,
    )?;
    let stamp = |i: i64| {
        chrono::DateTime::from_timestamp(1700000000 + i, 0)
            .unwrap()
            .to_rfc3339()
    };
    let hr = family == "heart_rate_samples";
    let inputs = (0..12000).map(|i| {
        let origin = format!("00000000-0000-0000-0000-{i:012}");
        if hr {
            json!({"origin_record_id":origin,"sample_time":stamp(i),"bpm":71})
        } else {
            json!({"origin_record_id":origin,"start_time":stamp(i),"end_time":stamp(i+1),"metric_type":"steps","int_value":2,"device_tier":"watch"})
        }
    }).collect::<Vec<_>>();
    let mut req: CanonicalHealthIngestRequest = serde_json::from_value(json!({(family):inputs}))?;
    println!("{family} schema {initial} -> {archive}");
    for action in ["insert", "edit", "delete"] {
        if action == "edit" {
            let before = size(&db)?;
            db.apply_migrations_up_to(archive)?;
            println!("upgrade {} bytes", size(&db)? - before);
        }
        if action != "insert" {
            for item in &mut req.heart_rate_samples {
                item.bpm = 74.;
                item.is_deleted = action == "delete";
            }
            for item in &mut req.activity_samples {
                item.int_value = Some(3);
                item.is_deleted = action == "delete";
            }
        }
        let before = size(&db)?;
        let count = |db: &Database| {
            db.conn().query_row(
                "SELECT count(*) FROM canonical_v1_source_history",
                [],
                |r| r.get::<_, i64>(0),
            )
        };
        let previous = count(&db)?;
        ingest_canonical_health_batch(&mut db, "ios", "watch", &req)?;
        ensure!(count(&db)? - previous == if action == "insert" { 0 } else { 12000 });
        println!("{action} growth {} bytes per 12000", size(&db)? - before);
        if action == "insert" {
            layout(
                &db,
                if hr {
                    "raw_hr_samples"
                } else {
                    "raw_activity_samples"
                },
            )?;
        }
        if action == "edit" {
            layout(&db, "canonical_v1_source_history")?;
        }
        let writes = db.conn().total_changes();
        req.batch_id = Some(format!("replay-{action}"));
        ingest_canonical_health_batch(&mut db, "ios", "watch", &req)?;
        ensure!(db.conn().total_changes() == writes);
    }
    Ok(())
}

fn checkpoint(db: &Database) -> Result<(i64, i64)> {
    Ok(db
        .conn()
        .query_row("PRAGMA wal_checkpoint(PASSIVE)", [], |r| {
            Ok((r.get(1)?, r.get(2)?))
        })?)
}

fn versions(schema: i64) -> Result<()> {
    let dir = tempfile::tempdir()?;
    let key = MasterKey::from_bytes([16; 32]);
    let file = dir.path().join("versions.db");
    let mut db = Database::open_file_up_to_version(&file, &key, schema)?;
    let wal = || {
        dir.path()
            .join("versions.db-wal")
            .metadata()
            .map(|m| m.len())
    };
    let reader = Database::open_file_readonly(&file, &key)?;
    let mut seed = 12345678u64;
    let empty = size(&db)?;
    let mut baseline = 0;
    let free = |db: &Database| {
        db.conn()
            .query_row("pragma freelist_count", [], |r| r.get::<_, i64>(0))
    };
    for rev in 1..=5 {
        let tx = db.conn_mut().transaction()?;
        if rev > 1 {
            let command = if schema >= 15 {
                "UPDATE canonical_v1_records SET valid_to=?1, data_json=vault_pack(data_json) WHERE kind='day' AND valid_to IS NULL"
            } else {
                "UPDATE canonical_v1_records SET valid_to=?1 WHERE kind='day' AND valid_to IS NULL"
            };
            tx.execute(command, [rev])?;
        }
        let released: i64 = tx.query_row("pragma freelist_count", [], |r| r.get(0))?;
        for day in 0..1000 {
            let mut t = 1650000000000i64 + day * 86400000;
            let stages: Vec<_> = (0..32)
                .map(|_| {
                    seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                    let start = t;
                    t += ((seed >> 16) % 1500000) as i64;
                    let stage = ["rem", "deep", "core", "awake"][seed as usize % 4];
                    json!({"stage":stage,"start_ms":start,"end_ms":t})
                })
                .collect();
            let payload = json!({
                "steps":rev+day,
                "sleep":{"stages":stages,"asleep_ms":23500000,"ecosystem":"ios"},
                "readiness":80,"hrv_milli_ms":40000,"distance_mm":2400000,
                "rhr_milli_bpm":51000,"workout_efforts":[],"source_counts":{"ios":10}
            })
            .to_string();
            tx.prepare_cached("INSERT INTO canonical_v1_records(kind,id,revision,data_json) VALUES('day',?1,?2,?3)")?.execute(params![format!("day-{day:06}"),rev,payload])?;
        }
        tx.commit()?;
        if rev == 1 {
            baseline = size(&db)?;
        }
        println!("total version growth {} bytes", size(&db)? - empty);
        let frames = checkpoint(&db)?;
        println!("schema {schema} rev {rev} growth {} free pages {released} -> {} WAL {} frames/checkpointed {frames:?}",size(&db)?-baseline,free(&db)?,wal()?);
        if rev == 1 {
            reader
                .conn()
                .execute_batch("BEGIN; SELECT count(*) FROM canonical_v1_records;")?;
        }
        if rev == 4 {
            layout(&db, "canonical_v1_records")?;
            ensure!(frames.0 > frames.1);
            reader.conn().execute_batch("COMMIT")?;
            let settled = checkpoint(&db)?;
            ensure!(settled.0 == settled.1);
            println!("reader released {settled:?} WAL {}", wal()?);
        }
    }
    let readable: i64 = reader.conn().query_row(
        "SELECT count(*) FROM canonical_v1_records WHERE kind='day' AND json_valid(vault_unpack(data_json))",
        [], |r|r.get(0))?;
    ensure!(readable == 5000);
    Ok(())
}

fn main() -> Result<()> {
    for schema in [14, 15] {
        versions(schema)?;
    }
    for family in ["heart_rate_samples", "activity_samples"] {
        for (initial, archive) in [(14, 14), (14, 15), (15, 15)] {
            samples(family, initial, archive)?;
        }
    }
    Ok(())
}
