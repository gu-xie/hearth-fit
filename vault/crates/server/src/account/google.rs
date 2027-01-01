//! Native Google sign-in. The loopback listener owns the single-use PKCE verifier.
//! Only the account Worker talks to Google. No ID or access token reaches the vault.
use super::{
    AccountError, AccountLinkPhase, AccountLinkService, AccountLinkState, LinkedAccountInfo,
};
use crate::control_plane::ControlPlaneError;
use axum::{extract::Query, http::StatusCode, routing::get, Router};
use base64::{
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
    Engine,
};
use chrono::Utc;
use pulsebridge_core::e2ee::generate_token_hex;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    sync::{Arc, Mutex},
    time::Duration,
};
use tokio::{net::TcpListener, sync::oneshot};
use url::Url;
use zeroize::Zeroizing;

#[derive(Default)]
pub(super) enum SignIn {
    #[default]
    Idle,
    Pending {
        url: String,
        cancel: oneshot::Sender<()>,
    },
    Registering,
    Replace {
        id: String,
        device_name: String,
    },
    Failed,
}

#[derive(Clone, Default, Serialize, Deserialize, Debug)]
#[serde(tag = "phase", rename_all = "snake_case")]
pub enum GoogleSignInStatus {
    #[default]
    Idle,
    Pending,
    Registering,
    Replace {
        device_name: String,
    },
    Failed,
}

#[derive(Deserialize)]
struct Callback {
    state: String,
    code: Option<String>,
    error: Option<String>,
}

impl AccountLinkService {
    pub fn google_sign_in_status(&self) -> GoogleSignInStatus {
        match &*self.sign_in.lock().unwrap() {
            SignIn::Idle => GoogleSignInStatus::Idle,
            SignIn::Pending { .. } => GoogleSignInStatus::Pending,
            SignIn::Registering => GoogleSignInStatus::Registering,
            SignIn::Replace { device_name, .. } => GoogleSignInStatus::Replace {
                device_name: device_name.clone(),
            },
            SignIn::Failed => GoogleSignInStatus::Failed,
        }
    }

    pub fn pending_google_url(&self) -> Option<String> {
        match &*self.sign_in.lock().unwrap() {
            SignIn::Pending { url, .. } => Some(url.clone()),
            _ => None,
        }
    }

    pub fn cancel_google_sign_in(&self) {
        let mut current = self.sign_in.lock().unwrap();
        // Once the Worker has consumed a grant we must retain the new credential.
        if !matches!(*current, SignIn::Registering) {
            if let SignIn::Pending { cancel, .. } = std::mem::take(&mut *current) {
                let _ = cancel.send(());
            }
        }
    }

    pub(super) fn phone_relay_url(&self, vault_id: &str) -> String {
        format!("{}/phone/{vault_id}", self.client().base_url())
    }

    pub async fn start_google_sign_in(&self, replace: bool) -> Result<String, AccountError> {
        if self.is_lan_only() {
            return Err(AccountError::LanOnlyMode);
        }
        let listener = TcpListener::bind(("127.0.0.1", 0))
            .await
            .map_err(anyhow::Error::from)?;
        let redirect_uri = format!(
            "http://{}/callback",
            listener.local_addr().map_err(anyhow::Error::from)?
        );
        let verifier = Zeroizing::new(generate_token_hex());
        let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
        let state = generate_token_hex();
        let client = self.client();
        let mut url = Url::parse(&format!("{}/api/v1/auth/mobile/start", client.base_url()))
            .map_err(anyhow::Error::from)?;
        if url.scheme() != "https"
            && !(url.scheme() == "http" && url.host_str() == Some("127.0.0.1"))
        {
            return Err(AccountError::InvalidInput(
                "Google sign-in needs HTTPS.".into(),
            ));
        }
        url.query_pairs_mut()
            .append_pair("platform", "macos")
            .append_pair("device_name", &self.vault_name())
            .append_pair("redirect_uri", &redirect_uri)
            .append_pair("code_challenge_method", "S256")
            .append_pair("code_challenge", &challenge)
            .append_pair("state", &state);
        let url = url.to_string();
        let (cancel, cancelled) = oneshot::channel();
        let replace_id = {
            let mut current = self.sign_in.lock().unwrap();
            if self.load_link_state()?.linked.is_some() {
                return Err(AccountError::AlreadyLinked);
            }
            let id = match (&*current, replace) {
                (SignIn::Replace { id, .. }, true) => Some(id.clone()),
                (SignIn::Pending { url, .. }, false) => return Ok(url.clone()),
                (SignIn::Registering, _) | (_, true) => {
                    return Err(AccountError::InvalidInput("Sign-in state changed.".into()))
                }
                _ => None,
            };
            *current = SignIn::Pending {
                url: url.clone(),
                cancel,
            };
            id
        };
        let service = self.clone();
        let attempt = url.clone();
        tokio::spawn(async move {
            let (tx, received) = oneshot::channel();
            let tx = Arc::new(Mutex::new(Some(tx)));
            let handler = move |Query(query): Query<Callback>| {
                let good = query.state == state;
                let tx = tx.clone();
                async move {
                    let headers = [
                        ("cache-control", "no-store"),
                        ("referrer-policy", "no-referrer"),
                    ];
                    if good {
                        if let Some(tx) = tx.lock().unwrap().take() {
                            let _ = tx.send(query);
                            return (
                                StatusCode::OK,
                                headers,
                                "Return to Hearth Fit Vault to finish signing in.",
                            );
                        }
                    }
                    (
                        StatusCode::BAD_REQUEST,
                        headers,
                        "Invalid sign-in. Return to Hearth Fit Vault.",
                    )
                }
            };
            let app = Router::new().route("/callback", get(handler));
            let callback = tokio::select! {
                result = received => result.ok(),
                _ = cancelled => return,
                _ = tokio::time::sleep(Duration::from_secs(300)) => None,
                _ = axum::serve(listener, app) => None,
            };
            {
                let mut current = service.sign_in.lock().unwrap();
                if !matches!(&*current, SignIn::Pending { url, .. } if *url == attempt) {
                    return;
                }
                *current = SignIn::Registering;
            }
            let next = if let Some(code) = callback
                .filter(|q| q.error.is_none())
                .and_then(|q| q.code)
                .filter(|c| !c.is_empty())
            {
                let registration = serde_json::json!({
                    "code": code,
                    "code_verifier": verifier.as_str(),
                    "redirect_uri": redirect_uri,
                    "device_name": service.vault_name(),
                    "app_version": service.version,
                    "vault_pubkey_x25519": STANDARD.encode(service.e2ee.public_bytes()),
                    "replace_vault_id": replace_id,
                });
                match client.register_vault(&registration).await {
                    Ok(resp) if service.finish_google_sign_in(&resp).is_ok() => SignIn::Idle,
                    Err(ControlPlaneError::ExistingVault { id, device_name }) => {
                        SignIn::Replace { id, device_name }
                    }
                    _ => SignIn::Failed,
                }
            } else {
                SignIn::Failed
            };
            *service.sign_in.lock().unwrap() = next;
            service.notify_tunnel_changed();
        });
        Ok(url)
    }

    fn finish_google_sign_in(
        &self,
        result: &crate::control_plane::VaultRegistration,
    ) -> anyhow::Result<()> {
        anyhow::ensure!(
            result.status == "linked"
                && !self.is_lan_only()
                && self.load_link_state()?.linked.is_none()
        );
        let vault_id = result.vault.id.clone();
        let account = &result.account;
        anyhow::ensure!(!account.google_sub.trim().is_empty() && !account.email.trim().is_empty());
        anyhow::ensure!(!vault_id.trim().is_empty() && !result.vault_token.trim().is_empty());
        let stored_in_keychain = self
            .credential_store
            .save_account_link_token(&result.vault_token)?;
        let now = Utc::now().to_rfc3339();
        self.save_link_state(&AccountLinkState {
            phase: AccountLinkPhase::Active,
            linked: Some(LinkedAccountInfo {
                vault_id,
                google_sub: account.google_sub.clone(),
                email: account.email.clone(),
                display_name: account.display_name.clone(),
                relay_ws_url: None,
                linked_at: now.clone(),
                local_confirmed: true,
                local_confirmed_at: Some(now),
                auto_phone_requests_enabled: true,
                stored_in_keychain,
            }),
            ..Default::default()
        })?;
        Ok(())
    }
}
