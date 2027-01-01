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
    mut rx: mpsc::Receiver<Request>,
) {
    let mut timer = tokio::time::interval(INTERVAL);
    timer.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let mut offered = None;
    loop {
        let request = tokio::select! {
            biased;
            req=rx.recv()=>match req { Some(req)=>req,None=>return },
            _=timer.tick()=>Request::Check,
        };
        let mut status = tx.borrow().clone();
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
            let latest = tokio::task::spawn_blocking(move || release::check(channel)).await??;
            // A click applies only to the exact signed version shown to the user.
            let confirmed = installing && latest == offered;
            offered = latest;
            if confirmed {
                if let Some(update) = offered.clone() {
                    ensure!(authorized());
                    let stage =
                        tokio::task::spawn_blocking(move || install::prepare(&update)).await??;
                    ensure!(authorized());
                    install::install(stage)?;
                }
            }
            Ok::<_, anyhow::Error>(())
        }
        .await;
        status.busy = false;
        status.available = offered.as_ref().map(|u| u.version.clone());
        status.label = match (result, status.available.as_ref()) {
            (Err(_), _) if installing => "Update failed · current version kept".into(),
            (Err(_), _) => "Couldn’t check for updates".into(),
            (_, Some(v)) => format!("Update available · {v}"),
            _ => format!("Vault {CURRENT} is up to date"),
        };
        tx.send_replace(status);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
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
