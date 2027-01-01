use pulsebridge_core::{
    canonical_triage::{
        ingest_canonical_health_batch, CanonicalHealthIngestRequest, CanonicalHeartRateIngestItem,
    },
    db::{Database, MasterKey},
    dedupe_bridge::{get_reconciled_passive, load_dedupe_snapshot, sync_vault_to_dedupe_engine},
};

#[test]
fn lost_receipt_restart_and_deletion_preserve_the_passive_report() -> anyhow::Result<()> {
    let tmp = tempfile::tempdir()?;
    let path = tmp.path().join("resume.db");
    let key = MasterKey::from_bytes([3; 32]);
    let mut req = CanonicalHealthIngestRequest {
        heart_rate_samples: (0..128)
            .map(|i| CanonicalHeartRateIngestItem {
                origin_record_id: format!("sample-{i}"),
                sample_time: chrono::DateTime::from_timestamp(1700000000 + i, 0)
                    .unwrap()
                    .to_rfc3339(),
                bpm: 75.,
                ..Default::default()
            })
            .collect(),
        ..Default::default()
    };
    let mut db = Database::open_file(&path, &key)?;
    ingest_canonical_health_batch(&mut db, "ios", "watch", &req)?;
    drop(db);
    let mut db = Database::open_file(&path, &key)?;
    sync_vault_to_dedupe_engine(&mut db)?;
    ingest_canonical_health_batch(&mut db, "ios", "watch", &req)?;
    assert!(load_dedupe_snapshot(&db)?.passive_samples.is_empty());
    assert_eq!(get_reconciled_passive(&db)?.len(), 128);
    req.heart_rate_samples.truncate(1);
    req.heart_rate_samples[0].is_deleted = true;
    ingest_canonical_health_batch(&mut db, "ios", "watch", &req)?;
    req.heart_rate_samples[0].is_deleted = false;
    let replay = ingest_canonical_health_batch(&mut db, "ios", "watch", &req)?;
    assert_eq!(replay.blocked_tombstoned, 1);
    assert_eq!(get_reconciled_passive(&db)?.len(), 127);
    Ok(())
}

#[test]
fn bulk_identity_survives_restart_and_finalizes_idempotently() -> anyhow::Result<()> {
    let tmp = tempfile::tempdir()?;
    let path = tmp.path().join("indexes.db");
    let key = MasterKey::from_bytes([4; 32]);
    let mut db = Database::open_file(&path, &key)?;
    let request = CanonicalHealthIngestRequest {
        batch_id: Some("bulk-v1/test".into()),
        heart_rate_samples: (0..1000)
            .map(|n| CanonicalHeartRateIngestItem {
                sample_time: chrono::DateTime::from_timestamp(1700000000 + n, 0)
                    .unwrap()
                    .to_rfc3339(),
                origin_record_id: format!("sample-{n}"),
                bpm: 75.,
                ..Default::default()
            })
            .collect(),
        ..Default::default()
    };
    let pending = |db: &Database| {
        db.conn().query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='idx_bulk_hr_identity')",
            [],
            |r| r.get::<_, bool>(0),
        )
    };
    ingest_canonical_health_batch(&mut db, "ios", "watch", &request)?;
    assert!(pending(&db)?);
    drop(db);
    let mut db = Database::open_file(&path, &key)?;
    ingest_canonical_health_batch(&mut db, "ios", "watch", &request)?;
    assert!(pending(&db)?);
    let finish = CanonicalHealthIngestRequest {
        batch_id: Some("finish-bulk-v1".into()),
        ..Default::default()
    };
    for _ in 0..2 {
        ingest_canonical_health_batch(&mut db, "ios", "watch", &finish)?;
    }
    assert!(!pending(&db)?);
    assert_eq!(
        db.conn()
            .query_row("SELECT count(*) FROM raw_hr_samples", [], |r| r
                .get::<_, usize>(0))?,
        1000
    );
    Ok(())
}
