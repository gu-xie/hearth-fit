use super::*;
use crate::{account::relay_bearer, build_router, routes::phone_relay_router};
use axum::{body::Body, http::Request as HttpRequest};
use http_body_util::BodyExt;
use pulsebridge_core::{
    db::Database,
    e2ee::{open_authenticated_envelope, sha256_hex, E2eeEnvelope},
};
use serde_json::{json, Value};
use tower::ServiceExt;

fn fixed_time() -> i64 {
    chrono::DateTime::parse_from_rfc3339("2026-11-02T12:00:00Z")
        .unwrap()
        .timestamp_millis()
}

fn fixture(phone: &E2eeKeypair) -> AppState {
    let master = MasterKey::from_bytes([42; 32]);
    let db = Database::open_in_memory(&master).unwrap();
    let state = AppState::new(db, &master, None, None, false).unwrap();
    {
        let db = state.db.lock().unwrap();
        for id in ["phone", "other"] {
            db.conn().execute("INSERT INTO devices (id,ecosystem,device_tier,display_name,api_token_hash,e2ee_public_key_hex,created_at)
                VALUES (?1,'ios','phone',?1,?2,?3,'2026-10-01T00:00:00Z')", params![id,sha256_hex(id.as_bytes()),phone.public_hex()]).unwrap();
        }
    }
    start(&state, fixed_time).unwrap();
    state
}

fn rows(input: &str) -> Vec<Value> {
    let pages: Vec<Value> = serde_json::from_str(input).unwrap();
    pages
        .iter()
        .flat_map(|p| p["response"]["records"].as_array().unwrap())
        .cloned()
        .collect()
}

fn publish(state: &AppState, records: &[Value], high: i64, zone: &str) {
    let mut db = state.db.lock().unwrap();
    let tx = db.conn_mut().transaction().unwrap();
    for r in records {
        let kind = r["kind"].as_str().unwrap();
        let id = r["id"].as_str().unwrap();
        let rev = r["revision"].as_i64().unwrap();
        tx.execute("UPDATE canonical_v1_records SET valid_to=?3, data_json=vault_pack(data_json) WHERE kind=?1 AND id=?2 AND valid_to IS NULL",
            params![kind,id,rev]).unwrap();
        tx.execute("INSERT INTO canonical_v1_records(kind,id,revision,reporting_date,data_json,replaced_by)
            VALUES(?1,?2,?3,?4,?5,?6)",params![kind,id,rev,r["data"]["date"].as_str(),
            (!r["data"].is_null()).then(||r["data"].to_string()),r["replaced_by"].as_str()]).unwrap();
    }
    tx.execute(
        "UPDATE canonical_v1_meta SET revision=?1,reporting_time_zone=?2,today='2026-11-02' WHERE id=1",
        params![high, zone],
    )
    .unwrap();
    tx.commit().unwrap();
}

#[test]
fn pinned_vectors_survive_writes_zone_change_replay_and_empty_revisions() {
    let state = fixture(&E2eeKeypair::generate());
    state
        .db
        .lock()
        .unwrap()
        .conn()
        .execute("DELETE FROM canonical_v1_records", [])
        .unwrap();
    let snapshot = rows(include_str!(
        "../../../../../docs/sync/fixtures/canonical-v1/snapshot.json"
    ));
    let changes = rows(include_str!(
        "../../../../../docs/sync/fixtures/canonical-v1/changes.json"
    ));
    let mut headers = HeaderMap::new();
    headers.insert("authorization", "Bearer phone".parse().unwrap());
    let (dev, _) = authenticate_read_e2ee_device(&state, &headers).unwrap();
    let fetch = |path, token: &Value, target| -> Value {
        serde_json::from_slice(
            &page(&state, &dev, path, token.as_str(), target, fixed_time).unwrap(),
        )
        .unwrap()
    };
    publish(&state, &snapshot, 10, "America/Chicago");
    let mut cursor = Value::Null;
    for (path, expected, high) in [(SNAPSHOT, &snapshot, 10), (CHANGES, &changes, 12)] {
        for (i, record) in expected.iter().enumerate() {
            let p = fetch(path, &cursor, 1);
            assert_eq!(p["version"], 1);
            assert_eq!(p["revision"], high);
            assert_eq!(p["reporting_time_zone"], "America/Chicago");
            assert_eq!(p["records"], json!([record]));
            if i == 0 {
                if path == SNAPSHOT {
                    publish(&state, &changes, 12, "America/Chicago");
                } else {
                    let mut split = snapshot.last().unwrap().clone();
                    split["revision"] = json!(13);
                    publish(&state, &[split], 13, "UTC");
                }
            } else {
                let replay = fetch(path, &cursor, 1);
                assert_eq!(p["records"], replay["records"]);
                assert_eq!(p["revision"], replay["revision"]);
            }
            if i + 1 == expected.len() {
                assert!(p["next_cursor"].is_null());
                cursor = p["changes_cursor"].clone();
            } else {
                assert!(p["changes_cursor"].is_null());
                cursor = p["next_cursor"].clone();
                let other = if path == SNAPSHOT { CHANGES } else { SNAPSHOT };
                assert!(matches!(
                    page(&state, &dev, other, cursor.as_str(), 1, fixed_time),
                    Err(Error::Invalid)
                ));
            }
            assert!(cursor.is_string());
        }
        if high == 10 {
            let all = fetch(CHANGES, &cursor, PAGE_BYTES);
            assert_eq!(all["records"], json!(changes));
        }
    }
    let split = fetch(CHANGES, &cursor, PAGE_BYTES);
    assert_eq!(split["reporting_time_zone"], "UTC");
    assert_eq!(split["records"][0]["id"], "w2");
    assert_eq!(split["records"].as_array().unwrap().len(), 1);
    publish(&state, &[], 10000, "UTC");
    let empty = fetch(CHANGES, &split["changes_cursor"], PAGE_BYTES);
    assert_eq!(empty["revision"], 10000);
    assert_eq!(empty["records"], json!([]));
    let live = fetch(SNAPSHOT, &Value::Null, PAGE_BYTES);
    assert_eq!(
        live["records"].as_array().unwrap().len(),
        snapshot.len() - 1
    );
    assert!(live["records"]
        .as_array()
        .unwrap()
        .iter()
        .all(|r| !r["data"].is_null()));
    publish(&state, &[], 9, "UTC");
    assert!(matches!(
        page(
            &state,
            &dev,
            CHANGES,
            empty["changes_cursor"].as_str(),
            1,
            fixed_time
        ),
        Err(Error::Gone)
    ));
}

async fn get_page(router: &Router, path: &str, auth: &str, expected: u16) -> Vec<u8> {
    let request = HttpRequest::get(path)
        .header("authorization", format!("Bearer {auth}"))
        .body(Body::empty())
        .unwrap();
    let response = router.clone().oneshot(request).await.unwrap();
    assert_eq!(response.status(), expected);
    if expected == 200 {
        assert_eq!(
            response.headers()["content-type"],
            "application/vnd.pulsebridge.e2ee+json"
        );
    }
    response
        .into_body()
        .collect()
        .await
        .unwrap()
        .to_bytes()
        .to_vec()
}

#[tokio::test]
async fn encrypted_lan_to_relay_checkpoint_rejects_wrong_scope_and_repair() {
    let phone = E2eeKeypair::generate();
    let state = fixture(&phone);
    let lan = build_router(state.clone());
    let relay = phone_relay_router(state.clone());
    let decrypt = |bytes: &[u8], path: &str| -> Value {
        let env: E2eeEnvelope = serde_json::from_slice(bytes).unwrap();
        assert_eq!(env.version, 2);
        assert!(open_authenticated_envelope(
            &phone,
            &state.e2ee.public_hex(),
            "GET",
            "/wrong",
            &env
        )
        .is_err());
        let plain =
            open_authenticated_envelope(&phone, &state.e2ee.public_hex(), "GET", path, &env)
                .unwrap();
        serde_json::from_slice(&plain).unwrap()
    };
    let snapshot = decrypt(&get_page(&lan, SNAPSHOT, "phone", 200).await, SNAPSHOT);
    let packed = get_page(&lan, &format!("{SNAPSHOT}?encoding=zlib"), "phone", 200).await;
    let envelope: E2eeEnvelope = serde_json::from_slice(&packed).unwrap();
    let plain =
        open_authenticated_envelope(&phone, &state.e2ee.public_hex(), "GET", SNAPSHOT, &envelope)
            .unwrap();
    assert_eq!(plain.first(), Some(&0x78));
    get_page(&lan, &format!("{SNAPSHOT}?encoding=invalid"), "phone", 400).await;
    let token = snapshot["changes_cursor"].as_str().unwrap();
    let url = format!("{CHANGES}?cursor={token}");
    let credential = relay_bearer(&sha256_hex(b"phone"));
    let unchanged = decrypt(&get_page(&relay, &url, &credential, 200).await, CHANGES);
    assert_eq!(unchanged["records"], json!([]));
    assert_eq!(unchanged["changes_cursor"], snapshot["changes_cursor"]);
    assert_eq!(unchanged["revision"], snapshot["revision"]);
    state.set_paused(true);
    get_page(&relay, &url, &credential, 503).await;
    state.set_paused(false);
    get_page(&relay, &url, "phone", 401).await;
    get_page(&lan, &url, &state.owner_token, 403).await;
    get_page(&lan, CHANGES, "phone", 400).await;
    get_page(&lan, &format!("{SNAPSHOT}?cursor={token}"), "phone", 400).await;
    get_page(&lan, &format!("{url}&cursor={token}"), "phone", 400).await;
    get_page(&lan, &format!("{url}AAAA"), "phone", 400).await;
    get_page(&lan, &url, "other", 400).await;
    get_page(&build_router(fixture(&phone)), &url, "phone", 400).await;
    state
        .db
        .lock()
        .unwrap()
        .conn()
        .execute(
            "UPDATE devices SET revoked_at='2026-11-01' WHERE id='phone'",
            [],
        )
        .unwrap();
    get_page(&relay, &url, &credential, 403).await;
    state
        .db
        .lock()
        .unwrap()
        .conn()
        .execute(
            "UPDATE devices SET api_token_hash=?1,revoked_at=NULL WHERE id='phone'",
            [sha256_hex(b"repaired")],
        )
        .unwrap();
    get_page(&lan, &url, "repaired", 400).await;
    state
        .db
        .lock()
        .unwrap()
        .conn()
        .execute(
            "UPDATE devices SET e2ee_public_key_hex=NULL WHERE id='phone'",
            [],
        )
        .unwrap();
    get_page(&lan, SNAPSHOT, "repaired", 403).await;
}

#[test]
fn both_continuations_seek_without_sorting() {
    let state = fixture(&E2eeKeypair::generate());
    let db = state.db.lock().unwrap();
    for sql in [CURRENT, LIVE, EVENTS] {
        let mut plan = db
            .conn()
            .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
            .unwrap();
        let mut rows = plan.raw_query();
        let mut details = Vec::new();
        while let Some(row) = rows.next().unwrap() {
            details.push(row.get::<_, String>(3).unwrap());
        }
        assert!(
            details
                .iter()
                .any(|s| s.contains("SEARCH canonical_v1_records")),
            "{details:?}"
        );
        assert!(
            !details.iter().any(|s| s.contains("TEMP B-TREE")),
            "{details:?}"
        );
    }
}

#[test]
fn source_commits_publish_before_poll_and_rollback_together() -> anyhow::Result<()> {
    use pulsebridge_core::sync_conflicts::{push_training_batch, TrainingSyncPushRequest};
    use pulsebridge_reconcile::engine::SyncEngine;
    let state = fixture(&E2eeKeypair::generate());
    let mut headers = HeaderMap::new();
    headers.insert("authorization", "Bearer phone".parse()?);
    let (device, _) = authenticate_read_e2ee_device(&state, &headers).unwrap();
    let poll = |path, cursor: Option<&str>| -> Value {
        let bytes = page(&state, &device, path, cursor, PAGE_BYTES, || {
            chrono::Utc::now().timestamp_millis()
        })
        .unwrap();
        serde_json::from_slice(&bytes).unwrap()
    };
    // Duration edits affect strain on days with a measured step count.
    let activity = serde_json::from_value(json!({"activity_samples":[{
        "origin_record_id":"steps","metric_type":"steps","int_value":5000,
        "start_time":"2026-09-01T12:00:00Z","end_time":"2026-09-01T12:30:00Z"
    }]}))?;
    pulsebridge_core::canonical_triage::ingest_canonical_health_batch(
        &mut state.db.lock().unwrap(),
        "ios",
        "phone",
        &activity,
    )?;
    let snapshot = poll(SNAPSHOT, None);
    let since = snapshot["changes_cursor"].as_str();
    let revision = || current(state.db.lock().unwrap().conn()).unwrap().revision;
    let push = |id: &str, base: i64, op: Value| {
        let batch: TrainingSyncPushRequest = serde_json::from_value(json!({
            "batch_id":id,"mutations":[{"mutation_id":id,"base_revision":base,"op":op}]
        }))
        .unwrap();
        push_training_batch(&mut state.db.lock().unwrap(), "phone", "ios", &batch)
    };
    // A committed edit can have no canonical record of its own.
    let prior = revision();
    let gym = push(
        "gym",
        0,
        json!({"kind":"upsert_gym","id":"gym","name":"Home","unit":"lb","equipment":[],"bar_range":{},"dumbbell_range":{}}),
    )?;
    let created = revision();
    assert!(created > prior, "gym creation was invisible to replication");
    push(
        "units",
        gym.vault_revision,
        json!({"kind":"upsert_gym","id":"gym","unit":"kg"}),
    )?;
    assert!(
        revision() > created,
        "unit edit was invisible to replication"
    );
    let preference =
        json!({"kind":"upsert_preference","scope":"global","pref_key":"rest_timer_sec","value":75});
    let before = revision();
    push("preference", 0, preference.clone())?;
    let pref = revision();
    assert!(pref > before);
    assert!(push("preference", 0, preference)?.idempotent_replay);
    assert_eq!(revision(), pref);
    let empty = poll(CHANGES, since);
    assert_eq!(empty["revision"], pref);
    assert_eq!(empty["records"], json!([]));
    SyncEngine::append_policy_version(
        &mut state.db.lock().unwrap(),
        "phone",
        "2026-09-01T00:00:00Z",
        "test",
    )?;
    let policy = revision();
    assert!(policy > pref);
    let initial = push(
        "new",
        0,
        json!({"kind":"upsert_workout","id":"lift","status":"completed","gym_id":"gym",
        "split":"Pull","minutes":30,"plan":{},"started_at":"2026-09-01T12:00:00Z","finished_at":"2026-09-01T12:30:00Z"}),
    )?;
    let first = revision();
    assert!(first > policy);
    let edit = json!({"kind":"upsert_workout","id":"lift","minutes":45,"finished_at":"2026-09-01T12:45:00Z"});
    state.db.lock().unwrap().conn().execute_batch(
        "CREATE TEMP TRIGGER publication_fault BEFORE UPDATE ON canonical_v1_meta
        BEGIN SELECT RAISE(ABORT,'test rollback'); END;",
    )?;
    assert!(push("edit", initial.vault_revision, edit.clone()).is_err());
    assert_eq!(revision(), first);
    {
        let db = state.db.lock().unwrap();
        assert_eq!(
            db.conn().query_row(
                "SELECT minutes FROM training_workouts WHERE id='lift'",
                [],
                |r| r.get::<_, i64>(0)
            )?,
            30
        );
        db.conn().execute_batch("DROP TRIGGER publication_fault")?;
    }
    push("edit", initial.vault_revision, edit)?;
    let second = revision();
    assert!(second > first);
    let delta = poll(CHANGES, since);
    assert_eq!(delta["revision"], second);
    let records = delta["records"].as_array().unwrap();
    for rev in [first, second] {
        for kind in ["workout", "day"] {
            assert!(
                records
                    .iter()
                    .any(|r| r["revision"] == rev && r["kind"] == kind),
                "missing {kind} at {rev} in {records:?}"
            );
        }
    }
    assert_eq!(
        poll(CHANGES, delta["changes_cursor"].as_str())["records"],
        json!([])
    );
    Ok(())
}

#[test]
fn rollover_refreshes_only_at_the_start_of_a_transfer() {
    let state = fixture(&E2eeKeypair::generate());
    let mut headers = HeaderMap::new();
    headers.insert("authorization", "Bearer phone".parse().unwrap());
    let (device, _) = authenticate_read_e2ee_device(&state, &headers).unwrap();
    state
        .db
        .lock()
        .unwrap()
        .conn()
        .execute("DELETE FROM canonical_v1_records", [])
        .unwrap();
    publish(&state, &[], 10, "UTC");
    let data = page(&state, &device, SNAPSHOT, None, PAGE_BYTES, fixed_time).unwrap();
    let first: Value = serde_json::from_slice(&data).unwrap();
    assert_eq!(first["revision"], 10);
    let data = page(
        &state,
        &device,
        CHANGES,
        first["changes_cursor"].as_str(),
        PAGE_BYTES,
        || fixed_time() + 86_400_000,
    )
    .unwrap();
    let next: Value = serde_json::from_slice(&data).unwrap();
    assert_eq!(next["revision"], 11);
    assert_eq!(next["records"][0]["kind"], "today");
    assert_eq!(next["records"][0]["data"]["date"], "2026-11-03");
}

#[test]
fn persisted_pairing_resumes_pinned_utf8_keys_across_restart() -> anyhow::Result<()> {
    let dir = tempfile::tempdir()?;
    let path = dir.path().join("synthetic.db");
    let key = MasterKey::from_bytes([7; 32]);
    let phone = E2eeKeypair::generate();
    let open = || AppState::new(Database::open_file(&path, &key)?, &key, None, None, false);
    let mut headers = HeaderMap::new();
    headers.insert("authorization", "Bearer phone".parse()?);
    let state = open()?;
    {
        let db = state.db.lock().unwrap();
        db.conn().execute("INSERT INTO devices(id,ecosystem,device_tier,display_name,api_token_hash,e2ee_public_key_hex,created_at)
            VALUES ('phone','ios','phone','fixture',?1,?2,'2026-10-01T00:00:00Z')",
            params![sha256_hex(b"phone"),phone.public_hex()])?;
    }
    start(&state, fixed_time).unwrap();
    state
        .db
        .lock()
        .unwrap()
        .conn()
        .execute("DELETE FROM canonical_v1_records", [])?;
    let mut sample = rows(include_str!(
        "../../../../../docs/sync/fixtures/canonical-v1/snapshot.json"
    ))
    .pop()
    .unwrap();
    sample["revision"] = json!(10);
    sample["id"] = json!("\u{10000}");
    let mut earlier = sample.clone();
    earlier["id"] = json!("\u{e000}");
    publish(&state, &[sample.clone(), earlier.clone()], 10, "UTC");
    let (device, _) = authenticate_read_e2ee_device(&state, &headers).unwrap();
    let first: Value =
        serde_json::from_slice(&page(&state, &device, SNAPSHOT, None, 1, fixed_time).unwrap())?;
    assert_eq!(first["records"], json!([earlier]));
    drop(state);
    let state = open()?;
    let (device, _) = authenticate_read_e2ee_device(&state, &headers).unwrap();
    let second: Value = serde_json::from_slice(
        &page(
            &state,
            &device,
            SNAPSHOT,
            first["next_cursor"].as_str(),
            1,
            || panic!("continuation refreshed clock"),
        )
        .unwrap(),
    )?;
    assert_eq!(second["records"], json!([sample]));
    assert!(second["changes_cursor"].is_string());
    Ok(())
}

#[test]
fn compressed_versions_resume_on_a_read_only_connection() -> anyhow::Result<()> {
    let dir = tempfile::tempdir()?;
    let path = dir.path().join("archive.db");
    let key = MasterKey::from_bytes([12; 32]);
    let data = json!({"stages": ["深い睡眠".repeat(500)]}).to_string();
    {
        let db = Database::open_file(&path, &key)?;
        db.conn()
            .execute_batch("DELETE FROM canonical_v1_records")?;
        db.conn().execute(
            "INSERT INTO canonical_v1_records(kind,id,revision,data_json,valid_to)
             VALUES ('day','a',1,vault_pack(?1),2),('day','b',1,vault_pack(?1),2),
                    ('day','a',2,NULL,NULL),('day','b',2,'{}',NULL)",
            [&data],
        )?;
    }
    let db = Database::open_file_readonly(&path, &key)?;
    for since in [None, Some(0)] {
        // The compressed pair fits in the budget. The decoded pair does not.
        let (first, more) = read(db.conn(), 1, 2, since, None, data.len() + 200).unwrap();
        assert!(more);
        assert_eq!(first.len(), 1);
        assert_eq!(first[0].data.as_ref().unwrap().get(), data);
        let (second, more) = read(
            db.conn(),
            1,
            2,
            since,
            Some(first[0].key.clone()),
            data.len() + 200,
        )
        .unwrap();
        assert!(!more);
        assert_eq!(second.len(), 1);
        assert_eq!(second[0].key.id, "b");
        assert_eq!(second[0].data.as_ref().unwrap().get(), data);
    }
    let (latest, _) = read(db.conn(), 2, 2, Some(1), None, PAGE_BYTES).unwrap();
    assert_eq!(latest.len(), 2);
    assert!(latest[0].data.is_none());
    assert_eq!(latest[1].data.as_ref().unwrap().get(), "{}");
    Ok(())
}
