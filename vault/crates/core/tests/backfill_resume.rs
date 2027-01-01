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
