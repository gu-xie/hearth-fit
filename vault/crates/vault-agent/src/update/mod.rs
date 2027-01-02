//! One serialized updater for the Mac tray and the account's update socket.
mod install;
mod release;
mod socket;

use crate::dashboard::linked;
use anyhow::{ensure, Result};
use pulsebridge_server::{account::AccountTunnelDesiredConfig, AppState};
use serde::Serialize;
use std::{
    fs,
    io::Write,
    path::{Path, PathBuf},
    time::Duration,
};
use tokio::sync::{mpsc, watch};

pub(crate) use install::{ready, startup};
const CURRENT: &str = env!("CARGO_PKG_VERSION");
const INTERVAL: Duration = Duration::from_secs(24 * 3600);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "kebab-case")]
pub(crate) enum Channel {
    Stable,
    PreRelease,
}

impl Channel {
    fn load(path: &Path) -> Self {
        match fs::read_to_string(path) {
            Ok(s) if s.trim() == "pre-release" => Self::PreRelease,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound && CURRENT.starts_with("0.") => {
                Self::PreRelease
            }
            _ => Self::Stable,
        }
    }

    fn save(self, path: &Path) -> Result<()> {
        let mut file = tempfile::NamedTempFile::new_in(path.parent().unwrap())?;
        file.write_all(match self {
            Self::Stable => b"stable\n",
            Self::PreRelease => b"pre-release\n",
        })?;
        file.as_file().sync_all()?;
        file.persist(path)?;
        Ok(())
    }
}

#[derive(Clone)]
pub(crate) struct Status {
    pub channel: Channel,
    pub available: Option<String>,
    pub busy: bool,
    pub label: String,
}

enum Request {
    Automatic,
    Check,
    Switch(Channel),
    Install(Option<AccountTunnelDesiredConfig>),
}

#[derive(Clone)]
pub(crate) struct Handle {
    pub status: watch::Receiver<Status>,
    requests: mpsc::Sender<Request>,
}

impl Handle {
    pub fn switch(&self, channel: Channel) {
        self.request(Request::Switch(channel));
    }
    pub fn check(&self) {
        self.request(Request::Check);
    }
    pub fn install(&self) {
        self.request(Request::Install(None));
    }

    fn request(&self, request: Request) {
        let status = self.status.borrow();
        if !status.busy && (!matches!(request, Request::Install(_)) || status.available.is_some()) {
            let _ = self.requests.try_send(request);
        }
    }
}

pub(crate) fn start(rt: &tokio::runtime::Runtime, state: AppState, root: &Path) -> Handle {
    let path = root.join("update-channel");
    let (tx, status) = watch::channel(Status {
        channel: Channel::load(&path),
        available: None,
        busy: true,
        label: "Checking for updates…".into(),
    });
    let (requests, rx) = mpsc::channel(1);
    let handle = Handle { status, requests };
    rt.spawn(socket::run(state.clone(), handle.clone()));
    rt.spawn(run(state, path, tx, rx));
    handle
}

async fn run(
    state: AppState,
    path: PathBuf,
    tx: watch::Sender<Status>,
    rx: mpsc::Receiver<Request>,
) {
    run_with(state, path, tx, rx, release::check, install::prepare).await
}

async fn run_with(
    state: AppState,
    path: PathBuf,
    tx: watch::Sender<Status>,
    mut rx: mpsc::Receiver<Request>,
    check: fn(Channel) -> Result<Option<release::Update>>,
    prepare: fn(&release::Update) -> Result<tempfile::TempDir>,
) {
    let mut timer = tokio::time::interval(INTERVAL);
    timer.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let mut offered = None;
    let attempted = path.with_file_name("last-update-attempt");
    let mut deferred = false;
    loop {
        let request = tokio::select! {
            biased;
            req=rx.recv()=>match req { Some(req)=>req,None=>return },
            _=timer.tick()=>Request::Automatic,
            _=tokio::time::sleep(Duration::from_secs(30)), if deferred=>Request::Automatic,
        };
        let mut status = tx.borrow().clone();
        let automatic = matches!(request, Request::Automatic);
        if automatic && deferred && state.try_update().is_none() {
            continue;
        }
        deferred = false;
        let installing = matches!(request, Request::Install(_));
        if let Request::Switch(channel) = request {
            if channel.save(&path).is_err() {
                status.label = "Couldn’t save update channel".into();
                tx.send_replace(status);
                continue;
            }
            status.channel = channel;
            status.available = None;
            offered = None;
        }
        let channel = status.channel;
        status.busy = true;
        status.label = if installing {
            "Verifying update…"
        } else {
            "Checking for updates…"
        }
        .into();
        tx.send_replace(status.clone());
        let result = async {
            let remote = match &request {
                Request::Install(Some(cfg)) => Some(cfg),
                _ => None,
            };
            let authorized = || remote.is_none_or(|cfg| linked(&state, cfg));
            ensure!(authorized());
            let latest = tokio::task::spawn_blocking(move || check(channel)).await??;
            // A remote or menu request can only accept the exact previous offer.
            let confirmed = installing && latest == offered;
            offered = latest;
            if !(automatic || confirmed) {
                return Ok(());
            }
            let Some(update) = offered.clone() else {
                return Ok(());
            };
            if automatic && already_attempted(&attempted, &update.version)? {
                return Ok(());
            }
            // No lock is held while contacting GitHub or Apple.
            if state.try_update().is_none() {
                deferred = true;
                return Ok(());
            }
            ensure!(authorized());
            let version = update.version.clone();
            let stage = tokio::task::spawn_blocking(move || prepare(&update)).await??;
            ensure!(authorized());
            let Some(_idle) = state.try_update() else {
                deferred = true;
                return Ok(());
            };
            // Written before exchanging bundles, so rollback cannot start a restart loop.
            remember_attempt(&attempted, &version)?;
            if let Err(error) = install::install(stage) {
                let _ = fs::remove_file(&attempted);
                return Err(error);
            }
            Ok::<_, anyhow::Error>(())
        }
        .await;
        status.busy = false;
        status.available = offered.as_ref().map(|u| u.version.clone());
        status.label = match (result, status.available.as_ref()) {
            (Ok(()), Some(_)) if deferred => "Update waiting for sync to finish".into(),
            (Err(_), _) if installing || automatic && status.available.is_some() => {
                "Update failed · current version kept".into()
            }
            (Err(_), _) => "Couldn’t check for updates".into(),
            (_, Some(v)) => format!("Update available · {v}"),
            _ => format!("Vault {CURRENT} is up to date"),
        };
        tx.send_replace(status);
    }
}

fn already_attempted(path: &Path, version: &str) -> Result<bool> {
    match fs::read_to_string(path) {
        Ok(value) => Ok(value == version),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(e.into()),
    }
}

fn remember_attempt(path: &Path, version: &str) -> Result<()> {
    let mut tmp = tempfile::NamedTempFile::new_in(path.parent().unwrap())?;
    tmp.write_all(version.as_bytes())?;
    tmp.as_file().sync_all()?;
    tmp.persist(path)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test(start_paused = true)]
    async fn scheduled_offer_waits_for_idle_then_stages_without_a_click() {
        use pulsebridge_core::db::{Database, MasterKey};
        use std::sync::atomic::{AtomicUsize, Ordering};
        static STAGED: AtomicUsize = AtomicUsize::new(0);
        let key = MasterKey::from_bytes([16; 32]);
        let state = AppState::new(
            Database::open_in_memory(&key).unwrap(),
            &key,
            None,
            None,
            false,
        )
        .unwrap();
        let root = tempfile::tempdir().unwrap();
        let (tx, mut status) = watch::channel(Status {
            channel: Channel::PreRelease,
            available: None,
            busy: true,
            label: String::new(),
        });
        let (_no_clicks, rx) = mpsc::channel(1);
        let task = tokio::spawn(run_with(
            state,
            root.path().join("channel"),
            tx,
            rx,
            |_| release::tests::signed_offer("9.1.0", b"test").map(Some),
            |_| {
                STAGED.fetch_add(1, Ordering::SeqCst);
                anyhow::bail!("stop before exchanging any real app")
            },
        ));
        for phase in 0..2 {
            for _ in 0..100_000 {
                tokio::task::yield_now().await;
                if status.has_changed().unwrap() && !status.borrow_and_update().busy {
                    break;
                }
            }
            assert!(!status.borrow().busy);
            assert_eq!(status.borrow().available.as_deref(), Some("9.1.0"));
            assert_eq!(STAGED.load(Ordering::SeqCst), phase);
            if phase == 0 {
                assert!(status.borrow().label.contains("waiting"));
                tokio::time::advance(Duration::from_secs(61)).await;
            }
        }
        task.abort();
    }

    #[test]
    fn rollback_skips_only_the_failed_release_on_automatic_checks() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("last-update-attempt");
        assert!(!already_attempted(&path, "0.2.5").unwrap());
        remember_attempt(&path, "0.2.5").unwrap();
        assert!(already_attempted(&path, "0.2.5").unwrap());
        assert!(!already_attempted(&path, "0.2.6").unwrap());
    }

    #[test]
    fn local_channel_persists_and_corrupt_preferences_fail_closed() {
        let temp = tempfile::tempdir().unwrap();
        let path = temp.path().join("channel");
        assert_eq!(
            Channel::load(&path),
            if CURRENT.starts_with("0.") {
                Channel::PreRelease
            } else {
                Channel::Stable
            }
        );
        for channel in [Channel::Stable, Channel::PreRelease] {
            channel.save(&path).unwrap();
            assert_eq!(Channel::load(&path), channel);
        }
        fs::write(&path, b"broken").unwrap();
        assert_eq!(Channel::load(&path), Channel::Stable);
        assert_eq!(INTERVAL.as_secs(), 86400);
    }
}
