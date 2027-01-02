//! The writer publishes one immutable version per changed key. Readers pin a
//! revision and seek by the keys documented in docs/sync/canonical-v1.md.
/// Compress each complete response independently before v2 authentication.
/// Keep raw JSON when compression would expand it. JSON starts with '{',
/// while a zlib stream uses the CMF byte 0x78 for a 32K DEFLATE window.
pub fn encode_page(json: Vec<u8>, zlib: bool) -> Vec<u8> {
    if zlib {
        let encoded = miniz_oxide::deflate::compress_to_vec_zlib(&json, 1);
        if encoded.len() < json.len() {
            return encoded;
        }
    }
    json
}

mod activity;
pub(crate) mod archive;
mod days;
mod workouts;
#[cfg(any(test, feature = "analytics-v2"))]
pub(crate) use workouts::Heart;

use crate::{db::Database, dedupe_bridge};
use anyhow::{ensure, Context, Result};
use chrono::{DateTime, Days, NaiveDate, Utc};
use chrono_tz::Tz;
use rusqlite::{params, Connection, OptionalExtension, Transaction};
use serde_json::{json, Value};
use std::collections::BTreeSet;

pub(crate) fn install(tx: &Transaction<'_>) -> Result<()> {
    tx.execute_batch(include_str!("../../migrations/0013_canonical_v1.sql"))?;
    let zone = iana_time_zone::get_timezone()
        .ok()
        .and_then(|s| s.parse::<Tz>().ok())
        .unwrap_or(Tz::UTC);
    tx.execute(
        "INSERT INTO canonical_v1_meta VALUES(1,0,?1,?1,NULL,NULL)",
        [zone.name()],
    )?;
    install_source_triggers(tx, false)?;
    tx.execute_batch(
        "CREATE TRIGGER v1_device_added AFTER INSERT ON devices BEGIN
        INSERT INTO canonical_v1_dirty VALUES('sources','','') ON CONFLICT DO NOTHING; END;
        CREATE TRIGGER v1_device_updated AFTER UPDATE OF revoked_at,ecosystem ON devices BEGIN
        INSERT INTO canonical_v1_dirty VALUES('sources','','') ON CONFLICT DO NOTHING; END;
        CREATE TRIGGER v1_device_removed AFTER DELETE ON devices BEGIN
        INSERT INTO canonical_v1_dirty VALUES('sources','','') ON CONFLICT DO NOTHING; END;",
    )?;
    dedupe_bridge::reconcile_sources(tx)?;
    publish(tx, Utc::now().timestamp_millis())?;
    Ok(())
}

pub(crate) fn install_source_metrics(tx: &Transaction<'_>) -> Result<()> {
    tx.execute_batch(include_str!("../../migrations/0014_source_metrics.sql"))?;
    install_triggers(tx, "raw_workouts", "workouts", "''", "''", false)?;
    // Training-only edits signal publication without becoming the v1 high water.
    install_triggers(tx, "vault_revision_state", "revision", "''", "''", false)
}

pub(crate) fn install_archives(tx: &Transaction<'_>) -> Result<()> {
    install_source_triggers(tx, true)
}

fn install_source_triggers(tx: &Transaction<'_>, archive: bool) -> Result<()> {
    // Fixed schema identifiers only. Group high-volume samples by UTC date,
    // including the old date of a correction, without copying sample payloads.
    for (table, family, first, last) in [
        (
            "raw_activity_samples",
            "activity",
            "date(@.start_time)",
            "date(@.end_time)",
        ),
        (
            "raw_hr_samples",
            "hr",
            "date(@.sample_time)",
            "date(@.sample_time)",
        ),
        (
            "raw_hrv_samples",
            "baseline",
            "date(@.recorded_at_ms/1000.0,'unixepoch')",
            "date(@.recorded_at_ms/1000.0,'unixepoch')",
        ),
        (
            "raw_rhr_samples",
            "baseline",
            "date(@.recorded_at_ms/1000.0,'unixepoch')",
            "date(@.recorded_at_ms/1000.0,'unixepoch')",
        ),
        (
            "raw_sleep_sessions",
            "sleep",
            "date(@.end_ms/1000.0,'unixepoch')",
            "date(@.end_ms/1000.0,'unixepoch')",
        ),
        ("raw_workouts", "workouts", "''", "''"),
        ("workout_streams", "workouts", "''", "''"),
        ("training_workouts", "workouts", "''", "''"),
        ("training_sets", "workouts", "''", "''"),
        ("training_reviews", "workouts", "''", "''"),
        ("healthkit_workout_links", "workouts", "''", "''"),
        ("triage_decision_log", "workouts", "''", "''"),
        ("manual_unpair_rules", "workouts", "''", "''"),
        ("workout_pairs", "workouts", "''", "''"),
        ("canonical_triage_decisions", "workouts", "''", "''"),
        ("canonical_triage_conflicts", "workouts", "''", "''"),
        ("policy_versions", "all", "''", "''"),
        ("training_preferences", "preferences", "''", "''"),
        ("training_day_plan_overrides", "revision", "''", "''"),
        ("health_sample_tombstones", "revision", "''", "''"),
        ("tombstones", "revision", "''", "''"),
        ("raw_body_samples", "revision", "''", "''"),
        ("raw_vital_samples", "revision", "''", "''"),
    ] {
        if archive {
            if !table.starts_with("raw_") {
                continue;
            }
            for op in ["INSERT", "DELETE", "UPDATE"] {
                tx.execute_batch(&format!("DROP TRIGGER v1_{table}_{op}"))?;
            }
        }
        install_triggers(tx, table, family, first, last, archive)?;
    }
    Ok(())
}

fn install_triggers(
    tx: &Transaction<'_>,
    table: &str,
    family: &str,
    first: &str,
    last: &str,
    archive: bool,
) -> Result<()> {
    let raw = table.starts_with("raw_");
    let mut columns = Vec::new();
    if raw {
        // Only the schema's own column names are used to construct SQL.
        let mut stmt = tx.prepare("SELECT name FROM pragma_table_info(?1) ORDER BY cid")?;
        for col in stmt.query_map([table], |r| r.get::<_, String>(0))? {
            let col = col?;
            ensure!(col.chars().all(|c| c.is_ascii_alphanumeric() || c == '_'));
            columns.push(col);
        }
    }
    for op in ["INSERT", "DELETE", "UPDATE"] {
        let mut sql = format!("CREATE TRIGGER v1_{table}_{op} AFTER {op} ON {table} ");
        if raw && op == "UPDATE" {
            // Ingest timestamps and internal sync counters change on replay.
            let changes = columns
                .iter()
                .filter(|c| {
                    !matches!(c.as_str(), "ingested_at" | "updated_at" | "sync_version")
                })
                .map(|c| format!("old.{c} IS NOT new.{c}"))
                .collect::<Vec<_>>()
                .join(" OR ");
            sql.push_str(&format!("WHEN {changes} "));
        }
        sql.push_str("BEGIN ");
        if raw && op != "INSERT" {
            let pairs = columns
                .iter()
                .map(|c| {
                    if archive && c == "updated_at" && matches!(table, "raw_activity_samples" | "raw_hr_samples") {
                        "'updated_at',CASE WHEN old.id GLOB 's3:*' THEN coalesce(old.updated_at,old.ingested_at) ELSE old.updated_at END".to_string()
                    } else {
                        format!("'{c}',old.{c}")
                    }
                })
                .collect::<Vec<_>>()
                .join(",");
            // Finishing cardio enrichment is part of the same source write.
            // Reproject it, but never archive the intermediate display row.
            let source_change = if table == "raw_workouts" && op == "UPDATE" {
                " WHERE new.cardio_backfill_version <= old.cardio_backfill_version"
            } else {
                ""
            };
            let json = format!("json_object({pairs})");
            let payload = if archive { format!("vault_pack({json})") } else { json };
            sql.push_str(&format!("INSERT INTO canonical_v1_source_history(family,source_id,source_revision,superseded_at,old_json)
                SELECT '{table}',old.id,old.source_revision,revision+1,{payload} FROM canonical_v1_meta{source_change};"));
        }
        for side in ["old", "new"] {
            if (op == "INSERT" && side == "old") || (op == "DELETE" && side == "new") {
                continue;
            }
            // Explicit conflict target also works inside an outer UPSERT.
            let group = if family == "preferences" {
                format!("CASE WHEN {side}.pref_key IN ('reporting_time_zone','sleep_goal_minutes','age_years','max_heart_rate_bpm')
                    OR {side}.scope='strength_profile' THEN 'all' ELSE 'revision' END")
            } else {
                format!("'{family}'")
            };
            sql.push_str(&format!("INSERT INTO canonical_v1_dirty VALUES({group},coalesce({},''),coalesce({},'')) ON CONFLICT DO NOTHING;",
                first.replace('@',side),last.replace('@',side)));
        }
        tx.execute_batch(&(sql + " END;"))?;
    }
    Ok(())
}

fn local(zone: Tz, ms: i64) -> Result<DateTime<Tz>> {
    Ok(DateTime::from_timestamp_millis(ms)
        .context("invalid canonical timestamp")?
        .with_timezone(&zone))
}

fn preference(conn: &Connection, key: &str) -> Result<Value> {
    let raw: Option<String> = conn
        .query_row(
            "SELECT value_json FROM training_preferences WHERE pref_key=?1 AND scope='global'",
            [key],
            |r| r.get(0),
        )
        .optional()?;
    Ok(raw
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or(Value::Null))
}

fn safe_numbers(v: &Value) -> bool {
    match v {
        Value::Number(n) => n.as_i64().is_some_and(|i| i.unsigned_abs() < (1 << 53)),
        Value::Object(o) => o.values().all(safe_numbers),
        Value::Array(a) => a.iter().all(safe_numbers),
        _ => true,
    }
}

struct Writer<'a> {
    archive: bool,
    conn: &'a Connection,
    revision: i64,
    zone: Tz,
}

impl Writer<'_> {
    /// Avoid replicating unchanged days when a baseline window is invalidated.
    fn put(
        &self,
        kind: &str,
        id: &str,
        date: Option<NaiveDate>,
        data: Option<&Value>,
        replacement: Option<&str>,
    ) -> Result<bool> {
        if let Some(data) = data {
            ensure!(
                safe_numbers(data),
                "canonical value outside v1 integer domain"
            );
        }
        let raw = data.map(serde_json::to_string).transpose()?;
        let old:Option<Option<String>>=self.conn.prepare_cached(
            "SELECT data_json FROM canonical_v1_records WHERE kind=?1 AND id=?2 AND valid_to IS NULL")?
            .query_row([kind,id],|r|r.get(0)).optional()?;
        if old.flatten() == raw {
            return Ok(false);
        }
        let close = if self.archive {
            "UPDATE canonical_v1_records SET valid_to=?3, data_json=vault_pack(data_json)
             WHERE kind=?1 AND id=?2 AND valid_to IS NULL"
        } else {
            "UPDATE canonical_v1_records SET valid_to=?3 WHERE kind=?1 AND id=?2 AND valid_to IS NULL"
        };
        self.conn.prepare_cached(close)?
            .execute(params![kind,id,self.revision])?;
        self.conn.prepare_cached("INSERT INTO canonical_v1_records(kind,id,revision,reporting_date,data_json,replaced_by) VALUES(?1,?2,?3,?4,?5,?6)")?
            .execute(params![kind,id,self.revision,date,raw,replacement])?;
        Ok(true)
    }
    fn today(&self, date: NaiveDate, now: i64) -> Result<()> {
        let raw:Option<String>=self.conn.query_row(
            "SELECT data_json FROM canonical_v1_records WHERE kind='day' AND id=?1 AND valid_to IS NULL AND data_json IS NOT NULL",[date],|r|r.get(0)).optional()?;
        let day: Value = raw
            .map(|s| serde_json::from_str(&s))
            .transpose()?
            .unwrap_or(Value::Null);
        let eligible = day["sleep"]["end_ms"].as_i64().is_some_and(|end| {
            (0..=129_600_000).contains(&now.saturating_sub(end))
                && local(self.zone, end).is_ok_and(|dt| dt.date_naive() == date)
        });
        let data = json!({
            "date": date, "steps": day["steps"], "strain_milli": day["strain_milli"],
            "sleep": eligible.then_some(&day["sleep"]),
            "readiness": eligible.then_some(&day["readiness"]),
            "message": (!eligible).then_some("No sleep recorded last night")
        });
        self.put("today", "today", Some(date), Some(&data), None)?;
        Ok(())
    }
}

#[derive(Default)]
struct Dirty {
    all: bool,
    families: BTreeSet<String>,
    dates: BTreeSet<NaiveDate>,
    hr: BTreeSet<NaiveDate>,
}

impl Dirty {
    fn read(conn: &Connection) -> Result<Self> {
        let mut changes = Self::default();
        let mut stmt = conn.prepare("SELECT family,first_day,last_day FROM canonical_v1_dirty")?;
        let mut rows = stmt.query([])?;
        while let Some(row) = rows.next()? {
            let family: String = row.get(0)?;
            changes.families.insert(family.clone());
            changes.all |= family == "all";
            if let (Ok(first), Ok(last)) = (row.get::<_, NaiveDate>(1), row.get::<_, NaiveDate>(2))
            {
                // A UTC day can spill to the adjacent reporting dates.
                let end = last
                    + Days::new(if matches!(family.as_str(), "baseline" | "sleep") {
                        29
                    } else {
                        1
                    });
                let days = (first - Days::new(1)).iter_days().take_while(|d| *d <= end);
                if family == "hr" {
                    changes.hr.extend(days);
                } else {
                    changes.dates.extend(days);
                }
            }
        }
        Ok(changes)
    }
}

pub(crate) fn sleep_due(conn: &Connection, wake: Option<i64>, now: i64) -> Result<bool> {
    // The wall clock can also move backwards past an already selected wake.
    Ok(wake.is_some_and(|w| w <= now)
        || conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM canonical_v1_records WHERE kind='today' AND id='today'
         AND valid_to IS NULL AND json_extract(data_json,'$.sleep.end_ms')>?1)",
            [now],
            |r| r.get::<_, bool>(0),
        )?)
}

/// Advance the civil day or a pending completion before pinning a new pull.
/// An ordinary pull with no changes does no projection or history scan.
pub fn refresh(db: &mut Database, now_ms: i64) -> Result<i64> {
    let tx = db.conn_mut().transaction()?;
    if tx.query_row("SELECT EXISTS(SELECT 1 FROM canonical_v1_dirty WHERE family IN ('all','workouts','sleep'))",[],|r|r.get::<_,bool>(0))? {
        dedupe_bridge::reconcile_sources(&tx)?;
    }
    let rev = publish(&tx, now_ms)?;
    tx.commit()?;
    Ok(rev)
}

/// Commit a change to the connected source inventory with its source card.
/// Reconciliation for health and training writes runs in their own writers.
pub fn commit_devices(tx: Transaction<'_>) -> Result<()> {
    publish(&tx, Utc::now().timestamp_millis())?;
    tx.commit()?;
    Ok(())
}

pub(crate) fn publish(tx: &Transaction<'_>, now: i64) -> Result<i64> {
    // Older versioned migration/rollback callers have no v1 tables.
    if !tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='canonical_v1_meta')",
        [],
        |r| r.get::<_, bool>(0),
    )? {
        return Ok(0);
    }
    let (previous, stored, initial, prior, wake) = tx.query_row(
        "SELECT revision,reporting_time_zone,initial_zone,today,next_wake FROM canonical_v1_meta WHERE id=1",
        [],|r|Ok((r.get::<_,i64>(0)?,r.get::<_,String>(1)?,r.get::<_,String>(2)?,r.get::<_,Option<NaiveDate>>(3)?,r.get::<_,Option<i64>>(4)?)))?;
    let mut dirty = Dirty::read(tx)?;
    dirty.all |= previous == 0;
    let zone = if dirty.all {
        preference(tx, "reporting_time_zone")?
            .as_str()
            .and_then(|s| s.parse().ok())
            .unwrap_or(initial.parse::<Tz>()?)
    } else {
        stored.parse::<Tz>()?
    };
    let today = local(zone, now)?.date_naive();
    let due = sleep_due(tx, wake, now)?;
    if !dirty.all && dirty.families.is_empty() && prior == Some(today) && !due {
        return Ok(previous);
    }
    let writer = Writer {
        archive: archive::installed(tx)?,
        conn: tx,
        revision: previous + 1,
        zone,
    };
    if dirty.all
        || dirty.families.contains("workouts")
        || dirty.families.contains("sources")
        || !dirty.hr.is_empty()
    {
        workouts::project(&writer, &mut dirty)?;
    }
    if due {
        dirty.families.insert("sleep".into());
    }
    if dirty.all || !dirty.dates.is_empty() || dirty.families.contains("sleep") {
        days::project(&writer, &mut dirty, now)?;
    }
    writer.today(today, now)?;
    let next: Option<i64> = tx.query_row(
        "SELECT min(end_ms) FROM raw_sleep_sessions WHERE is_deleted=0 AND end_ms>?1",
        [now],
        |r| r.get(0),
    )?;
    tx.execute("UPDATE canonical_v1_meta SET revision=?1,reporting_time_zone=?2,today=?3,next_wake=?4 WHERE id=1",params![writer.revision,zone.name(),today,next])?;
    tx.execute("DELETE FROM canonical_v1_dirty", [])?;
    Ok(writer.revision)
}

fn normalize_arrays(data: &mut Value) {
    for (path, keys) in [
        (
            "/sources",
            &["ecosystem", "origin_record_id", "device_id"][..],
        ),
        ("/sets", &["id"][..]),
        ("/workout_efforts", &["id"][..]),
        ("/review_ids", &[][..]),
        ("/hr/ecosystems", &[][..]),
    ] {
        if let Some(items) = data.pointer_mut(path).and_then(Value::as_array_mut) {
            items.sort_by(|a, b| {
                if keys.is_empty() {
                    return a.as_str().cmp(&b.as_str());
                }
                keys.iter()
                    .map(|k| a[*k].as_str())
                    .cmp(keys.iter().map(|k| b[*k].as_str()))
            });
        }
    }
    if let Some(stages) = data
        .pointer_mut("/sleep/stages")
        .and_then(Value::as_array_mut)
    {
        stages.sort_by(|a, b| {
            a["start_ms"]
                .as_i64()
                .cmp(&b["start_ms"].as_i64())
                .then_with(|| a["end_ms"].as_i64().cmp(&b["end_ms"].as_i64()))
                .then_with(|| a["stage"].as_str().cmp(&b["stage"].as_str()))
        });
    }
}

/// Hash the normalized live view inside one read transaction.
pub fn snapshot_hash(db: &Database) -> Result<String> {
    use sha2::{Digest, Sha256};
    let tx = db.conn().unchecked_transaction()?;
    let zone: String = tx.query_row(
        "SELECT reporting_time_zone FROM canonical_v1_meta WHERE id=1",
        [],
        |r| r.get(0),
    )?;
    let mut hash = Sha256::new();
    hash.update(br#"{"records":["#);
    {
        let mut query = tx.prepare(
            "SELECT kind,id,data_json FROM canonical_v1_records
            WHERE valid_to IS NULL AND data_json IS NOT NULL ORDER BY kind,id",
        )?;
        let mut rows = query.query([])?;
        let mut comma = false;
        while let Some(row) = rows.next()? {
            if comma {
                hash.update(b",");
            }
            comma = true;
            let mut data: Value = serde_json::from_str(&row.get::<_, String>(2)?)?;
            ensure!(safe_numbers(&data), "invalid v1 number");
            normalize_arrays(&mut data);
            let mut item =
                json!({"data":data,"id":row.get::<_,String>(1)?,"kind":row.get::<_,String>(0)?});
            item.sort_all_objects();
            hash.update(serde_json::to_vec(&item)?);
        }
    }
    hash.update(br#"],"reporting_time_zone":"#);
    hash.update(serde_json::to_vec(&zone)?);
    hash.update(br#","version":1}"#);
    tx.commit()?;
    Ok(hex::encode(hash.finalize()))
}
