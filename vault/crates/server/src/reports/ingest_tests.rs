//! Synthetic only. Set HEARTHFIT_QA_ROWS=4800000 for the release run.
use crate::{account::relay_bearer, build_router, routes::phone_relay_router, AppState};
use axum::{body::Body, http::Request, Router};
use http_body_util::BodyExt;
use pulsebridge_core::{
    canonical_triage::{CanonicalHealthIngestRequest, CanonicalHeartRateIngestItem},
    db::{Database, MasterKey},
    e2ee::{open_authenticated_envelope, seal_authenticated_envelope, sha256_hex, E2eeKeypair},
    web_analytics::{Cache, Selector},
};
use std::{
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::time::timeout;
use tower::ServiceExt;

const HEALTH: &str = "/api/v1/sync/canonical/health";
const LIMIT: Duration = Duration::from_secs(2);

struct Phone {
    router: Router,
    sender: E2eeKeypair,
    vault: String,
    auth: String,
}

impl Phone {
    async fn request(
        &self,
        path: &str,
        batch: Option<CanonicalHealthIngestRequest>,
    ) -> serde_json::Value {
        let (method, body) = match batch {
            Some(batch) => {
                let env = seal_authenticated_envelope(
                    &self.sender,
                    &self.vault,
                    "fixture",
                    "POST",
                    path,
                    &serde_json::to_vec(&batch).unwrap(),
                )
                .unwrap();
                ("POST", Body::from(serde_json::to_vec(&env).unwrap()))
            }
            None => ("GET", Body::empty()),
        };
        let request = Request::builder()
            .method(method)
            .uri(path)
            .header("authorization", &self.auth)
            .header("content-type", "application/vnd.pulsebridge.e2ee+json")
            .header("x-pulsebridge-relayed", "1")
            .body(body)
            .unwrap();
        let response = self.router.clone().oneshot(request).await.unwrap();
        assert_eq!(response.status(), 200, "{path} returned no receipt");
        let body = response.into_body().collect().await.unwrap().to_bytes();
        let plain = open_authenticated_envelope(
            &self.sender,
            &self.vault,
            method,
            path,
            &serde_json::from_slice(&body).unwrap(),
        )
        .unwrap();
        serde_json::from_slice(&plain).unwrap()
    }
}

fn page(base: usize, count: usize) -> CanonicalHealthIngestRequest {
    CanonicalHealthIngestRequest {
        batch_id: Some(format!("bulk-v1/{base}")),
        heart_rate_samples: (base..base + count)
            .map(|n| CanonicalHeartRateIngestItem {
                origin_record_id: uuid::Uuid::new_v5(
                    &uuid::Uuid::NAMESPACE_OID,
                    &(n as u64).to_be_bytes(),
                )
                .to_string(),
                sample_time: chrono::DateTime::from_timestamp(1_770_000_000 + n as i64, 0)
                    .unwrap()
                    .to_rfc3339(),
                bpm: 75.0,
                ..Default::default()
            })
            .collect(),
        ..Default::default()
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn uploads_during_dashboard_refresh_and_phone_unlock() {
    let rows = std::env::var("HEARTHFIT_QA_ROWS")
        .map(|v| v.parse::<usize>().unwrap())
        .unwrap_or(64);
    assert!(rows >= 2);
    let size = (rows / 2).min(2000);
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("synthetic.db");
    let key = MasterKey::from_bytes([42; 32]);
    let db = Database::open_file(&path, &key).unwrap();
    let sender = E2eeKeypair::generate();
    let hash = sha256_hex(b"synthetic-phone");
    db.conn()
        .execute(
            "INSERT INTO devices (id, ecosystem, device_tier, display_name, watch_name,
         api_token_hash, e2ee_public_key_hex, created_at)
         VALUES ('fixture','ios','phone','Fixture','Fixture',?1,?2,datetime('now'))",
            rusqlite::params![hash, sender.public_hex()],
        )
        .unwrap();
    let state = AppState::new(db, &key, Some(path), None, false).unwrap();
    let phone = Arc::new(Phone {
        router: phone_relay_router(state.clone()),
        sender,
        vault: state.e2ee.public_hex(),
        auth: format!("Bearer {}", relay_bearer(&hash)),
    });
    for reader in [
        &state.phone_reports.db,
        &state.trends_reports.db,
        &state.owner_reports.db,
        &state.dashboard_db,
        &state.auth_db,
    ] {
        let reader = reader.lock().unwrap();
        assert!(reader
            .conn()
            .is_readonly(rusqlite::DatabaseName::Main)
            .unwrap());
        assert_eq!(
            reader
                .conn()
                .query_row("PRAGMA journal_mode", [], |r| r.get::<_, String>(0))
                .unwrap(),
            "wal"
        );
    }

    // Stall the first actual SQLite scan, with its snapshot open, across two
    // five-second refresh ticks. A watchdog prevents hanging on regressions.
    let (started, ready) = tokio::sync::oneshot::channel();
    let (release, wait) = std::sync::mpsc::channel();
    let mut started = Some(started);
    state
        .trends_reports
        .db
        .lock()
        .unwrap()
        .conn()
        .progress_handler(
            50,
            Some(move || {
                if let Some(started) = started.take() {
                    let _ = started.send(());
                    return wait.recv_timeout(Duration::from_secs(15)).is_err();
                }
                false
            }),
        );
    let mut reports = tokio::task::JoinSet::new();
    for _ in 0..6 {
        let phone = phone.clone();
        reports.spawn(async move {
            let result = phone.request("/api/v1/sync/canonical/trends", None).await;
            assert_eq!(result["days"].as_array().unwrap().len(), 90);
        });
    }
    timeout(LIMIT, ready).await.unwrap().unwrap();
    timeout(LIMIT, async {
        while !state
            .trends_reports
            .pending
            .lock()
            .unwrap()
            .values()
            .any(|tx| tx.receiver_count() == 6)
        {
            tokio::task::yield_now().await;
        }
    })
    .await
    .expect("duplicate refreshes did not join one query");

    // While Trends holds its WAL snapshot, the same phone can read Sleep.
    let sleep = timeout(
        LIMIT,
        phone.request("/api/v1/sync/canonical/health/sleep", None),
    )
    .await
    .expect("Sleep queued behind Trends");
    assert_eq!(sleep["days"].as_array().unwrap().len(), 90);

    let owner = build_router(state.clone());
    let cache = Arc::new(std::sync::Mutex::new(
        Cache::new("fixture".into()).with_display_units(true),
    ));
    let mut ticks = tokio::time::interval(Duration::from_secs(5));
    let mut refreshes = tokio::task::JoinSet::new();
    let mut worst = Duration::ZERO;
    let mut uploaded = 0;
    let mut cycles = 0;
    let mut release = Some(release);
    while uploaded < rows {
        // Even the small CI fixture must overlap two wall-clock refreshes.
        let refresh = cycles == 0
            || uploaded + size >= rows && cycles == 1
            || tokio::time::Instant::now() >= ticks.deadline();
        if refresh {
            ticks.tick().await;
            cycles += 1;
            let reader = state.dashboard_db.clone();
            let cache = cache.clone();
            refreshes.spawn_blocking(move || {
                let db = reader.lock().unwrap();
                let _snapshot = db.conn().unchecked_transaction().unwrap();
                let result = cache
                    .lock()
                    .unwrap()
                    .read(
                        &db,
                        chrono::Utc::now().timestamp_millis(),
                        0,
                        Some(&Selector::Overview {}),
                        None,
                    )
                    .unwrap();
                assert!(result["vault_revision"].is_number());
            });
            for _ in 0..3 {
                let owner = owner.clone();
                let req = Request::builder()
                    .uri("/api/v1/overview")
                    .header("authorization", format!("Bearer {}", state.owner_token))
                    .body(Body::empty())
                    .unwrap();
                refreshes.spawn(async move {
                    assert_eq!(owner.oneshot(req).await.unwrap().status(), 200);
                });
            }
        }
        let count = size.min(rows - uploaded);
        let batch = page(uploaded, count);
        let upload = async {
            let start = Instant::now();
            let receipt = timeout(LIMIT, phone.request(HEALTH, Some(batch))).await;
            worst = worst.max(start.elapsed());
            assert!(worst < LIMIT, "worst upload {worst:?}");
            receipt
        };
        let unlock = async {
            if refresh {
                let result = timeout(LIMIT, phone.request("/api/v1/sync/pull", None)).await;
                assert!(result.expect("unlock timeout")["operations"].is_array());
            }
        };
        let (upload, ()) = tokio::join!(upload, unlock);
        assert_eq!(
            upload.expect("upload timeout")["accepted_heart_rate"],
            count
        );
        uploaded += count;
        if refresh && cycles == 2 {
            assert!(reports.try_join_next().is_none());
            release.take().unwrap().send(()).unwrap();
        }
    }
    while let Some(result) = reports.join_next().await {
        result.unwrap();
    }
    while let Some(result) = refreshes.join_next().await {
        result.unwrap();
    }
    // A fresh encrypted request for committed content still gets a receipt,
    // without even an audit row or a new revision on the writer.
    let before = state.db.lock().unwrap().conn().total_changes();
    let mut replay = page(0, size);
    replay.batch_id = Some("bulk-v1/replay".into());
    let receipt = phone.request(HEALTH, Some(replay)).await;
    assert_eq!(receipt["accepted_heart_rate"], size);
    assert_eq!(state.db.lock().unwrap().conn().total_changes(), before);
    let stored: usize = state
        .db
        .lock()
        .unwrap()
        .conn()
        .query_row("SELECT COUNT(*) FROM raw_hr_samples", [], |r| r.get(0))
        .unwrap();
    assert_eq!(stored, rows);
    assert!(cycles >= 2);
    println!(
        "records={stored} uploads={} refreshes={cycles} timeouts=0 http_503=0 worst={worst:?}",
        rows.div_ceil(size)
    );
}
