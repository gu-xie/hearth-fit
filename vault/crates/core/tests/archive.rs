//! Storage compatibility with pre-archive vaults, including mixed TEXT/BLOB history.
use anyhow::Result;
use pulsebridge_core::{
    canonical_triage::{ingest_canonical_health_batch, CanonicalHealthIngestRequest},
    db::{Database, MasterKey},
    export::export_full_vault,
};
use serde_json::{json, Value};

fn ingest(db: &mut Database, id: &str, n: i64) -> Result<()> {
    let req: CanonicalHealthIngestRequest = serde_json::from_value(json!({
        "activity_samples":[{"origin_record_id":id,"start_time":"2026-01-01T01:00:00Z",
          "end_time":"2026-01-01T01:01:00Z","metric_type":"steps","int_value":n}],
        "heart_rate_samples":[{"origin_record_id":id,"sample_time":"2026-01-01T01:00:00Z","bpm":n}]
    }))?;
    ingest_canonical_health_batch(db, "ios", "watch", &req)?;
    Ok(())
}

#[test]
fn upgrade_keeps_existing_ids_and_versions_and_reopens_mixed_history() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let path = dir.path().join("archive.db");
    let key = MasterKey::from_bytes([31; 32]);
    let mut db = Database::open_file_up_to_version(&path, &key, 14)?;
    ingest(&mut db, "legacy", 70)?;
    ingest(&mut db, "legacy", 71)?;
    let prior = export_full_vault(&db)?;
    db.apply_migrations_up_to(15)?;
    db.apply_migrations_up_to(15)?;
    let before = db.conn().total_changes();
    ingest(&mut db, "legacy", 71)?;
    assert_eq!(before, db.conn().total_changes());
    let after = export_full_vault(&db)?;
    assert_eq!(prior.raw_hr_samples, after.raw_hr_samples);
    assert_eq!(prior.raw_activity_samples, after.raw_activity_samples);
    ingest(&mut db, "legacy", 72)?;
    ingest(&mut db, "new", 75)?;
    let export = export_full_vault(&db)?;
    let hr = export
        .raw_hr_samples
        .iter()
        .find(|h| h.origin_record_id == "new")
        .unwrap();
    let activity = export
        .raw_activity_samples
        .iter()
        .find(|a| a.origin_record_id == "new")
        .unwrap();
    assert_ne!(hr.id, activity.id);
    assert_eq!(hr.updated_at.as_ref(), Some(&hr.ingested_at));
    assert_eq!(activity.updated_at.as_ref(), Some(&activity.ingested_at));
    assert!(hr.id.len() < prior.raw_hr_samples[0].id.len());
    drop(db);

    let mut db = Database::open_file(&path, &key)?;
    db.conn().execute_batch("CREATE TEMP TRIGGER fail_insert BEFORE INSERT ON raw_activity_samples BEGIN SELECT RAISE(ABORT,'rollback'); END;")?;
    assert!(ingest(&mut db, "retry", 88).is_err());
    db.conn().execute_batch("DROP TRIGGER fail_insert;")?;
    assert_eq!(
        db.conn()
            .query_row("SELECT last_key FROM sample_key_sequence", [], |r| r
                .get::<_, i64>(0))?,
        2
    );
    ingest(&mut db, "retry", 88)?;
    ingest(&mut db, "new", 76)?;
    let exported = export_full_vault(&db)?;
    assert_eq!(exported.raw_hr_samples.len(), 3);
    assert!(exported
        .raw_hr_samples
        .iter()
        .any(|h| h.id == hr.id && h.bpm == 76.));
    assert!(exported
        .raw_activity_samples
        .iter()
        .any(|a| a.id == activity.id && a.int_value == Some(76)));
    drop(db);

    let reader = Database::open_file_readonly(&path, &key)?;
    let mut query=reader.conn().prepare("SELECT typeof(old_json),vault_unpack(old_json) FROM canonical_v1_source_history ORDER BY sequence")?;
    let rows = query
        .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    assert_eq!(rows.len(), 6);
    for (i, (storage, raw)) in rows.iter().enumerate() {
        assert_eq!(storage, if i < 2 { "text" } else { "blob" });
        let v: Value = serde_json::from_str(raw)?;
        assert_eq!(
            v["bpm"].as_f64().or_else(|| v["int_value"].as_f64()),
            Some([70., 71., 75.][i / 2])
        );
        if i >= 4 {
            assert_eq!(v["updated_at"], v["ingested_at"]);
        }
    }
    let packed:i64=reader.conn().query_row("SELECT count(*) FROM canonical_v1_records WHERE valid_to IS NOT NULL AND typeof(data_json)='blob' AND json_valid(vault_unpack(data_json))",[],|r|r.get(0))?;
    assert!(packed > 0);
    Ok(())
}

#[test]
fn codec_round_trips_exact_text_tombstones_and_rejects_damage() -> Result<()> {
    let db = Database::open_in_memory(&MasterKey::from_bytes([32; 32]))?;
    for text in [
        None,
        Some("{}".to_owned()),
        Some(json!({"title":"走る 🏃".repeat(1000)}).to_string()),
    ] {
        let decoded: Option<String> =
            db.conn()
                .query_row("SELECT vault_unpack(vault_pack(?1))", [&text], |r| r.get(0))?;
        assert_eq!(decoded, text);
    }
    assert!(db
        .conn()
        .query_row("SELECT vault_unpack(x'7801ff')", [], |r| r
            .get::<_, String>(0))
        .is_err());
    Ok(())
}
