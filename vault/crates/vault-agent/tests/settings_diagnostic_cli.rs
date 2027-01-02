use pulsebridge_core::{
    db::{Database, MasterKey},
    sync_conflicts::{
        push_training_batch_with_edits, FieldEdits, PreferenceUpsertPayload, TrainingMutationOp,
        TrainingSyncMutation, TrainingSyncPushRequest,
    },
};
use serde_json::{json, Value};
use std::{
    fs,
    path::Path,
    process::{Command, Output},
};

const FIRST: &str = "fixture-phone-00000000-0000-4000-8000-000000abcdef";
const SECOND: &str = "fixture-legacy-private-id";

fn run(dir: &Path) -> Output {
    Command::new(env!("CARGO_BIN_EXE_pulsebridge-vault"))
        .args(["settings-diagnostic", "--json", "--data-dir"])
        .arg(dir)
        .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
        .env("RUST_LOG", "trace")
        .output()
        .unwrap()
}

fn setup(dir: &Path, seed: u8) -> Database {
    let key = MasterKey::from_bytes([seed; 32]);
    fs::write(dir.join("master.key"), key.to_hex()).unwrap();
    Database::open_file(&dir.join("pulsebridge.db"), &key).unwrap()
}

fn report(dir: &Path) -> Value {
    let out = run(dir);
    assert!(out.status.success());
    assert!(out.stderr.is_empty());
    let body = String::from_utf8(out.stdout).unwrap();
    assert!(!body.contains("fixture"));
    assert!(!body.contains(&fs::read_to_string(dir.join("master.key")).unwrap()));
    serde_json::from_str(&body).unwrap()
}

fn push(db: &mut Database, device: &str, seq: usize, stamp: &str) {
    let id = format!("fixture-mutation-{seq}");
    let mutation = TrainingSyncMutation {
        mutation_id: id.clone(),
        base_revision: 0,
        has_user_edit: true,
        changed_fields: None,
        op: TrainingMutationOp::UpsertPreference(PreferenceUpsertPayload {
            scope: "setting".into(),
            pref_key: "goal".into(),
            value: json!(format!("fixture-value-{seq}")),
        }),
    };
    let req = TrainingSyncPushRequest {
        batch_id: format!("fixture-batch-{seq}"),
        client_sent_at: None,
        mutations: vec![mutation],
    };
    let edits = FieldEdits::from([(id, [("value".into(), stamp.into())].into())]);
    let platform = if device == FIRST { "ios" } else { "android" };
    push_training_batch_with_edits(db, device, platform, &req, &edits, None).unwrap();
}

#[test]
fn distinguishes_observed_writers_and_conflicts_from_phone_state() {
    let tmp = tempfile::tempdir().unwrap();
    let mut db = setup(tmp.path(), 8);
    db.conn()
        .execute(
            "INSERT INTO devices(id,ecosystem,device_tier,display_name,created_at) VALUES
          (?1,'ios','phone','fixture-name','now'), (?2,'android','phone','fixture-name','now')",
            [FIRST, SECOND],
        )
        .unwrap();
    push(&mut db, FIRST, 1, "2024-01-01T00:00:01Z");
    push(&mut db, SECOND, 2, "2024-01-01T00:00:03Z");
    push(&mut db, FIRST, 3, "2024-01-01T00:00:02Z");
    let data = report(tmp.path());
    assert_eq!(data["device_snapshots"], "unavailable");
    let field = &data["vault_fields"][0];
    assert_eq!(field["field"]["label"], "setting:goal");
    assert_eq!(field["normalized_edit_ms"], 1704067203000_i64);
    assert!(field["modified_at_ms"].is_i64());
    assert_eq!(field["revision"], 3);
    assert_eq!(field["last_writer"], data["paired_phones"][0]);
    assert!(field["last_writer"]["suffix"].is_null());
    let history = data["conflict_history"].as_array().unwrap();
    assert_eq!(history.len(), 2);
    assert_eq!(history[0]["choice"], "incoming");
    assert_eq!(history[1]["choice"], "accepted");
    assert_eq!(history[0]["accepted"]["writer"]["suffix"], "abcdef");
    assert_eq!(history[0]["incoming"]["writer"], field["last_writer"]);
    assert_eq!(history[1]["accepted"]["writer"], field["last_writer"]);
    for conflict in history {
        assert_eq!(conflict["field"], field["field"]);
        assert_eq!(conflict["resolved_hash"], field["value_hash"]);
        assert_eq!(conflict["resolution_matches_choice"], true);
        assert_eq!(conflict.get("latest_edit_verified"), Some(&Value::Null));
        assert_ne!(
            conflict["accepted"]["value_hash"],
            conflict["incoming"]["value_hash"]
        );
    }
    db.conn()
        .execute("UPDATE sync_conflicts SET resolved_value_json='false'", [])
        .unwrap();
    assert_eq!(
        report(tmp.path())["conflict_history"][0]["resolution_matches_choice"],
        false
    );
}

#[test]
fn stable_scoped_hashes_read_only_committed_values_and_redact_dynamic_keys() {
    let tmp = tempfile::tempdir().unwrap();
    let db = setup(tmp.path(), 10);
    let sql = r#"INSERT INTO training_preferences VALUES
        ('setting','fixture-private-key','{"fixture-key":"fixture-text","age":18}','ios','fixture-source',1,'fixture-date'),
        ('strength_profile','default','{"age":18, "fixture-key":"fixture-text"}','ios','fixture-source',2,'fixture-date');
        INSERT INTO training_tombstones VALUES
        ('preference','setting:minutes',3,'fixture-source','{"value":"fixture-deleted"}','2024-01-01T00:00:00Z');"#;
    db.conn().execute_batch(sql).unwrap();
    let data = report(tmp.path());
    let fields = data["vault_fields"].as_array().unwrap();
    assert_eq!(fields.len(), 3);
    assert!(fields[0]["field"]["label"].is_null());
    assert!(fields[0]["modified_at_ms"].is_null());
    assert_eq!(fields[1]["deleted"], true);
    assert!(fields[1]["value_hash"].is_null());
    assert_eq!(fields[2]["members"].as_array().unwrap().len(), 2);
    assert_eq!(fields[2]["members"][0]["label"], "age");
    assert!(fields[2]["members"][1]["label"].is_null());
    assert_eq!(fields[2]["value_hash"].as_str().unwrap().len(), 64);
    assert_ne!(fields[0]["value_hash"], fields[2]["value_hash"]);
    let tx = db.conn().unchecked_transaction().unwrap();
    tx.execute("DELETE FROM training_preferences", []).unwrap();
    assert_eq!(report(tmp.path()), data);
    tx.rollback().unwrap();
    db.conn().execute(r#"UPDATE training_preferences SET value_json='{"fixture-key":"fixture-text","age":18}'"#, []).unwrap();
    assert_eq!(report(tmp.path()), data);
    let other = tempfile::tempdir().unwrap();
    setup(other.path(), 11).conn().execute_batch(sql).unwrap();
    assert_ne!(
        report(other.path())["vault_fields"][2]["value_hash"],
        fields[2]["value_hash"]
    );
}

#[test]
fn errors_are_generic_and_never_create_or_migrate_storage() {
    let tmp = tempfile::tempdir().unwrap();
    let dir = tmp.path().join("fixture-missing");
    let check = |dir: &Path| {
        let out = run(dir);
        assert!(!out.status.success());
        assert!(out.stdout.is_empty());
        assert_eq!(
            out.stderr,
            b"Error: Cannot read settings diagnostic from existing vault\n"
        );
    };
    check(&dir);
    assert!(!dir.exists());
    let dir = tmp.path();
    let key = MasterKey::from_bytes([13; 32]);
    fs::write(dir.join("master.key"), key.to_hex()).unwrap();
    let path = dir.join("pulsebridge.db");
    check(dir);
    assert!(!path.exists());
    let db = Database::open_file_up_to_version(&path, &key, 10).unwrap();
    check(dir);
    assert_eq!(db.schema_version().unwrap(), 10);
    drop(db);
    let db = Database::open_file(&path, &key).unwrap();
    db.conn()
        .execute(
            "INSERT INTO training_preferences VALUES
        ('setting','goal','fixture-invalid-json','ios','fixture-source',1,'now')",
            [],
        )
        .unwrap();
    check(dir);
}
