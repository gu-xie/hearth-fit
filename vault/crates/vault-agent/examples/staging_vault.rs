//! Isolated RC fixture. No filesystem, Keychain, production URL or live Google account.
//! The local test broker substitutes only the Google callback for a synthetic identity.
use anyhow::{ensure, Result};
use axum::body::Bytes;
use http::Request;
use http_body_util::{BodyExt, Full};
use hyper_util::rt::TokioIo;
use pulsebridge_core::{
    db::{Database, MasterKey},
    sync_conflicts::{pull_training_delta, push_training_batch},
};
use pulsebridge_server::{
    account::{GoogleSignInStatus, InMemoryCredentialStore},
    build_router, AppState,
};
use pulsebridge_vault::account_tunnel::run_account_tunnel_with_shutdown;
use serde_json::{json, Value};
use std::{sync::Arc, time::Duration};
use tokio::{net::TcpStream, sync::watch};
use url::Url;

const STAGING: &str = "https://staging-app.hearthfit.app";
const WORKOUT: &str = "00000000-0000-4000-8000-000000000025";
const GYM: &str = "00000000-0000-4000-8000-000000000024";

fn seed(db: &mut Database) -> Result<()> {
    let req = serde_json::from_value(json!({
        "batch_id":"staging-seed", "mutations":[
            {"mutation_id":"gym","base_revision":0,"op":{
                "kind":"upsert_gym","id":GYM,"name":"Staging Rack","unit":"lb","equipment":["barbell","bench","rack"],
                "bar_range":{"minimum":45,"maximum":315,"increment":5},"dumbbell_range":{"minimum":10,"maximum":80,"increment":5}
            }},
            {"mutation_id":"workout","base_revision":0,"op":{
                "kind":"upsert_workout","id":WORKOUT,"origin_record_id":WORKOUT,
                "status":"completed","gym_id":GYM,"split":"Upper body","minutes":45,
                "plan":{"split":"Upper body","minutes":45,
                    "gym":{"id":GYM,"name":"Staging Rack","unit":"lb","equipment":["barbell","bench","rack"],
                        "bar":{"minimum":45,"maximum":315,"increment":5},"dumbbell":{"minimum":10,"maximum":80,"increment":5}},
                    "lifts":[{"exercise":"benchPress","sets":[{"load":185,"reps":8,"isWarmup":false}]}],
                    "isCustom":true},
                "started_at":"2026-12-30T10:00:00Z","finished_at":"2026-12-30T10:45:00Z"
            }},
            {"mutation_id":"set","base_revision":0,"op":{
                "kind":"upsert_set","id":"00000000-0000-4000-8000-000000000026",
                "workout_id":WORKOUT,"completed_index":0,"exercise":"benchPress","load":185,
                "reps":8,"is_warmup":false,"logged_at":"2026-12-30T10:10:00Z"
            }}
        ]
    }))?;
    push_training_batch(db, "staging-seed", "ios", &req)?;
    let result = pull_training_delta(db, 0)?;
    ensure!(result.workouts.len() == 1 && result.sets.len() == 1 && result.gyms.len() == 1);
    Ok(())
}

async fn loopback(url: &Url, body: Option<Value>) -> Result<Bytes> {
    ensure!(url.scheme() == "http" && url.host_str() == Some("127.0.0.1"));
    let stream = TcpStream::connect(("127.0.0.1", url.port().unwrap())).await?;
    let (mut sender, conn) = hyper::client::conn::http1::handshake(TokioIo::new(stream)).await?;
    tokio::spawn(conn);
    let request = Request::builder()
        .method(if body.is_some() { "POST" } else { "GET" })
        .uri(&url[url::Position::BeforePath..])
        .header("host", url.authority())
        .header("content-type", "application/json")
        .body(Full::new(Bytes::from(
            body.map(|b| b.to_string()).unwrap_or_default(),
        )))?;
    let response = sender.send_request(request).await?;
    ensure!(
        response.status().is_success(),
        "Local broker or callback failed ({})",
        response.status()
    );
    Ok(response.into_body().collect().await?.to_bytes())
}

#[tokio::main]
async fn main() -> Result<()> {
    let key = MasterKey::from_bytes(rand::random());
    let mut db = Database::open_in_memory(&key)?;
    seed(&mut db)?;
    let state = AppState::with_account_config(
        db,
        &key,
        None,
        None,
        false,
        Arc::new(InMemoryCredentialStore::new()),
        STAGING.into(),
        "Staging Vault".into(),
        false,
    )?;
    let start = state.account.start_google_sign_in(false).await?;
    let redirect = Url::parse(&start)?
        .query_pairs()
        .find(|(k, _)| k == "redirect_uri")
        .unwrap()
        .1
        .into_owned();
    let result = loopback(
        &Url::parse("http://127.0.0.1:8766/callback")?,
        Some(json!({"start_url":start})),
    )
    .await?;
    let data: Value = serde_json::from_slice(&result)?;
    let callback = data["callback_url"]
        .as_str()
        .ok_or_else(|| anyhow::anyhow!("No synthetic callback"))?;
    ensure!(callback.starts_with(&format!("{redirect}?")));
    loopback(&Url::parse(callback)?, None).await?;
    tokio::time::timeout(Duration::from_secs(20), async {
        while matches!(
            state.account.google_sign_in_status(),
            GoogleSignInStatus::Pending | GoogleSignInStatus::Registering
        ) {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
    })
    .await?;
    ensure!(
        state.account.desired_tunnel_config()?.is_some(),
        "Staging registration failed"
    );
    let (shutdown, receiver) = watch::channel(false);
    let runner = tokio::spawn(run_account_tunnel_with_shutdown(
        build_router(state.clone()),
        state.clone(),
        receiver,
    ));
    println!("Staging vault registered");
    tokio::signal::ctrl_c().await?;
    shutdown.send(true)?;
    runner.await?;
    state.account.unlink(true).await?;
    Ok(())
}

#[test]
fn seed_is_available_on_first_pull() {
    let mut db = Database::open_in_memory(&MasterKey::from_bytes(rand::random())).unwrap();
    seed(&mut db).unwrap();
}
