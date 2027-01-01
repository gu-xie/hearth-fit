//! cargo run --release -p pulsebridge-core --example backfill -- 5000000 2000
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
        let req = CanonicalHealthIngestRequest {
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
        assert_eq!(receipt.accepted_heart_rate, end - base);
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
    let elapsed = start.elapsed().as_secs_f64();
    let stored: usize = db
        .conn()
        .query_row("SELECT count(*) FROM raw_hr_samples", [], |r| r.get(0))?;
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
