//! cargo run --release -p pulsebridge-core --example backfill -- 5000000 2000
//! Append mixed for one activity page per ten pages.
//! Synthetic records only. No app paths, devices or network.
use pulsebridge_core::{
    canonical_triage::{
        ingest_canonical_health_batch, CanonicalHealthIngestRequest, CanonicalHeartRateIngestItem,
    },
    db::{Database, MasterKey},
    e2ee::{open_authenticated_envelope, seal_authenticated_envelope, E2eeKeypair},
};
use std::time::{Duration, Instant};

fn main() -> anyhow::Result<()> {
    let mut args = std::env::args().skip(1);
    let total: usize = args.next().as_deref().unwrap_or("6000").parse()?;
    let page: usize = args.next().as_deref().unwrap_or("250").parse()?;
    let mixed = args.next().as_deref() == Some("mixed");
    assert!(page > 0 && total > 0);
    let dir = tempfile::tempdir()?;
    let path = dir.path().join("synthetic.db");
    let key = MasterKey::from_bytes([1; 32]);
    let mut db = Database::open_file(&path, &key)?;
    let sender = E2eeKeypair::generate();
    let receiver = E2eeKeypair::generate();
    let endpoint = "/api/v1/sync/canonical/health";
    let mut writes = Vec::new();
    let mut decrypt = Duration::ZERO;
    let start = Instant::now();
    for base in (0..total).step_by(page) {
        let end = total.min(base + page);
        let mut req = CanonicalHealthIngestRequest {
            batch_id: Some(format!("bulk-v1/{base}")),
            heart_rate_samples: (base..end)
                .map(|n| CanonicalHeartRateIngestItem {
                    origin_record_id: uuid::Uuid::new_v5(
                        &uuid::Uuid::NAMESPACE_OID,
                        &(n as u64).to_be_bytes(),
                    )
                    .to_string(),
                    sample_time: chrono::DateTime::from_timestamp(1_700_000_000 + n as i64, 0)
                        .unwrap()
                        .to_rfc3339(),
                    bpm: 75.0,
                    ..Default::default()
                })
                .collect(),
            ..Default::default()
        };
        if mixed && (base / page) % 10 == 9 {
            req.activity_samples = req
                .heart_rate_samples
                .drain(..)
                .enumerate()
                .map(
                    |(i, item)| pulsebridge_core::canonical_triage::CanonicalActivityIngestItem {
                        origin_record_id: item.origin_record_id,
                        metric_type: "steps".into(),
                        start_time: item.sample_time,
                        end_time: chrono::DateTime::from_timestamp(
                            1_700_000_001 + (base + i) as i64,
                            0,
                        )
                        .unwrap()
                        .to_rfc3339(),
                        real_value: Some(1.0),
                        ..Default::default()
                    },
                )
                .collect();
        }
        let env = seal_authenticated_envelope(
            &sender,
            &receiver.public_hex(),
            "bench",
            "POST",
            endpoint,
            &serde_json::to_vec(&req)?,
        )?;
        let t = Instant::now();
        let bytes =
            open_authenticated_envelope(&receiver, &sender.public_hex(), "POST", endpoint, &env)?;
        let parsed = serde_json::from_slice(&bytes)?;
        decrypt += t.elapsed();
        let t = Instant::now();
        let receipt = ingest_canonical_health_batch(&mut db, "ios", "bench", &parsed)?;
        writes.push(t.elapsed());
        assert_eq!(
            receipt.accepted_heart_rate + receipt.accepted_activity,
            end - base
        );
        if base == 0 {
            // Simulate a lost first receipt and process restart before the checkpoint.
            drop(db);
            db = Database::open_file(&path, &key)?;
            ingest_canonical_health_batch(&mut db, "ios", "bench", &parsed)?;
        }
        if end % 500_000 == 0 {
            println!("{end} rows in {:?}", start.elapsed());
        }
    }
    let rebuild = Instant::now();
    let mut writer = db.index_writer(&key)?.unwrap();
    let job = std::thread::spawn(move || writer.finish_bulk_index());
    let mut reads = Vec::new();
    let day = chrono::Utc::now().date_naive();
    while !job.is_finished() {
        let t = Instant::now();
        let report = pulsebridge_core::canonical_triage::build_canonical_trends(
            &db,
            day - chrono::Duration::days(89),
            day,
            0,
            8.0,
        )?;
        assert_eq!(report.days.len(), 90);
        reads.push(t.elapsed());
        std::thread::sleep(Duration::from_millis(50));
    }
    job.join().unwrap()?;
    assert!(!db.bulk_index_pending()?);
    println!(
        "Index finalization {:?}, {} concurrent reports, max {:?}",
        rebuild.elapsed(),
        reads.len(),
        reads.iter().max()
    );
    let elapsed = start.elapsed().as_secs_f64();
    let stored: usize = db.conn().query_row(
        "SELECT (SELECT count(*) FROM raw_hr_samples)+(SELECT count(*) FROM raw_activity_samples)",
        [],
        |r| r.get(0),
    )?;
    assert_eq!(stored, total);
    println!(
        "{stored} rows in {elapsed:.3}s, {:.0} rows/s, decrypt+parse {:?}, last write {:?}",
        total as f64 / elapsed,
        decrypt,
        writes.last().unwrap()
    );
    writes.sort();
    println!(
        "write p50 {:?}, p95 {:?}",
        writes[writes.len() / 2],
        writes[writes.len() * 95 / 100]
    );
    Ok(())
}
