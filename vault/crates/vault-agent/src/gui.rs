//! Native macOS Menu Bar app (`Hearth Fit Vault`) using `tao` + `tray-icon` + `wry`.
//!
//! Includes the Google account link flow (8-char code, opening `app.hearthfit.app` in the default
//! browser, background polling, Keychain storage, local confirmation on Mac) and one-tap approval
//! or denial of incoming phone enrollment requests with matching key codes (spec §8.1, §8.3–§8.5).

use crate::account_tunnel::run_account_tunnel_with_shutdown;
use crate::storage::{
    launch_agent_plist_path, render_launch_agent_plist, VaultAiKeyStore, VaultPaths,
};
use crate::tunnel::run_tunnel_with_shutdown;
use anyhow::{Context, Result};
use pulsebridge_core::db::Database;
use pulsebridge_server::account::{AccountLinkPhase, PollLinkOutcome};
use pulsebridge_server::control_plane::DEFAULT_CONTROL_PLANE_URL;
use pulsebridge_server::{build_router, seed_canonical_scenario, AppState};
use std::collections::HashMap;
use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::Arc;
use std::time::Duration;
use tao::dpi::LogicalSize;
use tao::event::{Event, StartCause, WindowEvent};
use tao::event_loop::{ControlFlow, EventLoopBuilder, EventLoopWindowTarget};
use tao::platform::macos::{ActivationPolicy, EventLoopExtMacOS, EventLoopWindowTargetExtMacOS};
use tao::window::{Window, WindowBuilder};
use tokio::sync::watch;
use tray_icon::menu::{CheckMenuItem, Menu, MenuEvent, MenuId, MenuItem, PredefinedMenuItem};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};
use wry::{WebView, WebViewBuilder};

static TRAY_TEMPLATE_PNG: &[u8] = include_bytes!("../assets/tray-icon-template.png");

const ID_OPEN_DASH: &str = "open_dash";
const ID_OPEN_PANEL: &str = "open_panel";
const ID_LINK_GOOGLE: &str = "link_google";
const ID_COPY_LINK_CODE: &str = "copy_link_code";
const ID_OPEN_LINK_BROWSER: &str = "open_link_browser";
const ID_CANCEL_LINK: &str = "cancel_link";
const ID_CONFIRM_ACCOUNT: &str = "confirm_account";
const ID_REJECT_ACCOUNT: &str = "reject_account";
const ID_MANAGE_ACCOUNT: &str = "manage_account";
const ID_PAUSE: &str = "pause";
const ID_COPY_KEY: &str = "copy_key";
const ID_OPEN_DATA: &str = "open_data";
const ID_LOGIN: &str = "login";
const ID_QUIT: &str = "quit";
const PREFIX_APPROVE: &str = "approve:";
const PREFIX_DENY: &str = "deny:";

enum GuiEvent {
    Menu(MenuEvent),
    RefreshMenu,
}

struct UiWindow {
    window: Window,
    _webview: WebView,
}

struct MenuSnapshot {
    menu: Menu,
    pending_code: Option<String>,
    pending_verify_url: Option<String>,
    enrollment_codes: HashMap<String, String>,
    tooltip: String,
}

fn load_tray_icon() -> Result<Icon> {
    let img = image::load_from_memory_with_format(TRAY_TEMPLATE_PNG, image::ImageFormat::Png)
        .context("decoding tray template icon")?
        .into_rgba8();
    let (w, h) = img.dimensions();
    Icon::from_rgba(img.into_raw(), w, h).context("building tray icon")
}

fn copy_to_clipboard(value: &str) -> Result<()> {
    let mut child = Command::new("pbcopy")
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin.write_all(value.as_bytes())?;
    }
    let _ = child.wait();
    Ok(())
}

fn is_launch_at_login_enabled() -> bool {
    launch_agent_plist_path().is_some_and(|p| p.exists())
}

fn set_launch_at_login(enabled: bool) -> Result<()> {
    let plist_path = launch_agent_plist_path().context("HOME unset")?;
    if enabled {
        let exe = std::env::current_exe()?;
        if let Some(parent) = plist_path.parent() {
            fs::create_dir_all(parent)?;
        }
        fs::write(&plist_path, render_launch_agent_plist(&exe))?;
    } else if plist_path.exists() {
        fs::remove_file(&plist_path)?;
    }
    Ok(())
}

fn resolve_bundled_static_dir(explicit: Option<PathBuf>) -> Option<PathBuf> {
    if let Some(dir) = explicit {
        return Some(dir);
    }
    let exe = std::env::current_exe().ok()?;
    // Inside `Hearth Fit Vault.app/Contents/MacOS/pulsebridge-vault` -> `../Resources/web`
    let candidate = exe.parent()?.parent()?.join("Resources").join("web");
    if candidate.join("index.html").exists() {
        return Some(candidate);
    }
    None
}

fn build_menu_snapshot(state: &AppState, port: u16) -> MenuSnapshot {
    let menu = Menu::new();
    let paused = state.is_paused();
    let status_label = if paused {
        "Ⅱ Sync Paused".to_string()
    } else {
        format!("✓ Hearth Fit Vault running · 127.0.0.1:{port}")
    };
    let _ = menu.append(&MenuItem::new(status_label, false, None));
    let _ = menu.append(&PredefinedMenuItem::separator());

    let mut pending_code = None;
    let mut pending_verify_url = None;
    let mut enrollment_codes = HashMap::new();
    let mut tooltip = "Hearth Fit Vault".to_string();

    if let Ok(acct) = state.account.status() {
        match acct.phase {
            AccountLinkPhase::Unlinked | AccountLinkPhase::Replaced => {
                if acct.phase == AccountLinkPhase::Replaced {
                    let _ = menu.append(&MenuItem::new(
                        "⚠ Primary vault replaced on account (local data kept)",
                        false,
                        None,
                    ));
                }
                if acct.lan_only {
                    let _ = menu.append(&MenuItem::new(
                        "LAN-only mode (manual 5-min pairing only)",
                        false,
                        None,
                    ));
                } else {
                    let _ = menu.append(&MenuItem::with_id(
                        MenuId::new(ID_LINK_GOOGLE),
                        "Link to Google account",
                        true,
                        None,
                    ));
                }
            }
            AccountLinkPhase::PendingLink => {
                if let Some(pending) = acct.pending_link {
                    tooltip = format!("Hearth Fit Vault · Link code {}", pending.code);
                    pending_code = Some(pending.code.clone());
                    pending_verify_url = Some(pending.verify_url);
                    let _ = menu.append(&MenuItem::with_id(
                        MenuId::new(ID_COPY_LINK_CODE),
                        format!("Link code: {} (Copy)", pending.code),
                        true,
                        None,
                    ));
                    let _ = menu.append(&MenuItem::with_id(
                        MenuId::new(ID_OPEN_LINK_BROWSER),
                        "Open app.hearthfit.app in Browser…",
                        true,
                        None,
                    ));
                    let _ = menu.append(&MenuItem::with_id(
                        MenuId::new(ID_CANCEL_LINK),
                        "Cancel Google Account Link",
                        true,
                        None,
                    ));
                }
            }
            AccountLinkPhase::AwaitingLocalConfirmation => {
                if let Some(linked) = acct.linked_account {
                    tooltip = "Hearth Fit Vault · Confirm linked Google account".to_string();
                    let _ = menu.append(&MenuItem::new(
                        format!("Linked: {} (Confirm on Mac)", linked.email),
                        false,
                        None,
                    ));
                    let _ = menu.append(&MenuItem::with_id(
                        MenuId::new(ID_CONFIRM_ACCOUNT),
                        format!("✓ Confirm {} & Enable Auto Pairing", linked.email),
                        true,
                        None,
                    ));
                    let _ = menu.append(&MenuItem::with_id(
                        MenuId::new(ID_REJECT_ACCOUNT),
                        "✕ Reject & Unlink Account",
                        true,
                        None,
                    ));
                }
            }
            AccountLinkPhase::Active => {
                if let Some(linked) = acct.linked_account {
                    let _ = menu.append(&MenuItem::new(
                        format!(
                            "Google Account: {} ({})",
                            linked.email, acct.control_plane_connection
                        ),
                        false,
                        None,
                    ));
                }
                if !acct.pending_enrollments.is_empty() {
                    tooltip = format!(
                        "Hearth Fit Vault · {} phone approval(s) pending",
                        acct.pending_enrollments.len()
                    );
                    let _ = menu.append(&PredefinedMenuItem::separator());
                    let _ = menu.append(&MenuItem::new("Approve new phone", false, None));
                    for req in acct.pending_enrollments.iter().take(5) {
                        enrollment_codes
                            .insert(req.request_id.clone(), req.matching_code.clone());
                        let _ = menu.append(&MenuItem::new(
                            format!(
                                "{} ({}) · Match code {}",
                                req.display_name, req.platform, req.matching_code
                            ),
                            false,
                            None,
                        ));
                        let _ = menu.append(&MenuItem::with_id(
                            MenuId::new(format!("{PREFIX_APPROVE}{}", req.request_id)),
                            format!("✓ Approve {} ({})", req.display_name, req.matching_code),
                            true,
                            None,
                        ));
                        let _ = menu.append(&MenuItem::with_id(
                            MenuId::new(format!("{PREFIX_DENY}{}", req.request_id)),
                            format!("✕ Deny {}", req.display_name),
                            true,
                            None,
                        ));
                    }
                }
                let _ = menu.append(&MenuItem::with_id(
                    MenuId::new(ID_MANAGE_ACCOUNT),
                    "Manage Google Account / Unlink…",
                    true,
                    None,
                ));
            }
        }
        let _ = menu.append(&PredefinedMenuItem::separator());
    }

    let _ = menu.append(&MenuItem::with_id(
        MenuId::new(ID_OPEN_DASH),
        "Open Hearth Fit Vault Dashboard",
        true,
        None,
    ));
    let _ = menu.append(&MenuItem::with_id(
        MenuId::new(ID_OPEN_PANEL),
        "Vault Control Panel…",
        true,
        None,
    ));
    if let Ok(providers) = state.ai_keys.list_metadata() {
        if let Some(gemini) = providers.iter().find(|p| p.provider == "gemini") {
            let label = if gemini.configured {
                let tail = gemini.last4.as_deref().unwrap_or("••••");
                format!("AI Key (Gemini): Set (…{tail})")
            } else {
                "AI Key (Gemini): Not set".to_string()
            };
            let _ = menu.append(&MenuItem::new(label, false, None));
        }
    }
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&MenuItem::with_id(
        MenuId::new(ID_PAUSE),
        if paused { "Resume Sync" } else { "Pause Sync" },
        true,
        None,
    ));
    let _ = menu.append(&MenuItem::with_id(
        MenuId::new(ID_COPY_KEY),
        "Copy Recovery Key",
        true,
        None,
    ));
    let _ = menu.append(&MenuItem::with_id(
        MenuId::new(ID_OPEN_DATA),
        "Open Data Folder",
        true,
        None,
    ));
    let _ = menu.append(&CheckMenuItem::with_id(
        MenuId::new(ID_LOGIN),
        "Launch at Login",
        true,
        is_launch_at_login_enabled(),
        None,
    ));
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&MenuItem::with_id(
        MenuId::new(ID_QUIT),
        "Quit Hearth Fit Vault",
        true,
        None,
    ));

    MenuSnapshot {
        menu,
        pending_code,
        pending_verify_url,
        enrollment_codes,
        tooltip,
    }
}

fn spawn_link_polling_task(rt: &Arc<tokio::runtime::Runtime>, state: AppState) {
    rt.spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(2));
        for _ in 0..310 {
            interval.tick().await;
            match state.account.poll_link_once().await {
                Ok(PollLinkOutcome::Pending { .. }) => continue,
                Ok(PollLinkOutcome::AwaitingLocalConfirmation { .. }) => {
                    state.emit_event(
                        "account_state_changed",
                        serde_json::json!({ "phase": "awaiting_local_confirmation" }),
                    );
                    break;
                }
                Ok(PollLinkOutcome::AlreadyLinked { .. }) => {
                    state.emit_event(
                        "account_state_changed",
                        serde_json::json!({ "phase": "active" }),
                    );
                    break;
                }
                Ok(PollLinkOutcome::Expired) => {
                    state.emit_event(
                        "account_state_changed",
                        serde_json::json!({ "phase": "unlinked", "reason": "expired" }),
                    );
                    break;
                }
                Err(pulsebridge_server::account::AccountError::NoPendingLink) => break,
                Err(err) => {
                    tracing::warn!(error = %err, "link poll attempt failed; will retry");
                }
            }
        }
    });
}

#[allow(clippy::too_many_arguments)]
pub fn run_gui(
    paths: VaultPaths,
    port_override: Option<u16>,
    demo: bool,
    static_dir: Option<PathBuf>,
    relay_override: Option<String>,
    control_plane_override: Option<String>,
    lan_only_override: bool,
) -> Result<()> {
    let first_run = !demo && paths.needs_first_run()?;
    paths.ensure_dir()?;
    let cfg = paths.load_config()?;
    let port = port_override.unwrap_or(cfg.local_port);
    let (master_key, master_hex, keychain_active) = paths.load_or_create_master_key()?;
    let mut db = Database::open_file(&paths.db_path, &master_key)?;
    if demo {
        seed_canonical_scenario(&mut db)?;
    }
    let resolved_static = resolve_bundled_static_dir(static_dir);
    let resolved_control_plane = control_plane_override
        .or(cfg.control_plane_url.clone())
        .or_else(|| {
            std::env::var("HEARTHFIT_CONTROL_PLANE_URL")
                .ok()
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        })
        .unwrap_or_else(|| DEFAULT_CONTROL_PLANE_URL.to_string());
    let lan_only = lan_only_override || cfg.lan_only;

    let state = AppState::with_account_config(
        db,
        &master_key,
        Some(paths.db_path.clone()),
        resolved_static,
        keychain_active,
        Arc::new(paths.clone()),
        resolved_control_plane,
        cfg.device_name.clone(),
        lan_only,
    )?
    .with_ai_key_store(Arc::new(VaultAiKeyStore::new(paths.clone())));
    let router = build_router(state.clone());

    let rt = Arc::new(tokio::runtime::Builder::new_multi_thread().enable_all().build()?);
    let (shutdown_tx, shutdown_rx) = watch::channel(false);

    // Bind the local loopback listener synchronously BEFORE launching the menu bar or opening any owner-token URL,
    // so a port conflict fails cleanly and never sends `#token=...` to another local process.
    let addr = format!("127.0.0.1:{port}");
    let std_listener = std::net::TcpListener::bind(&addr)
        .with_context(|| format!("failed to bind local Hearth Fit Vault port {addr}"))?;
    std_listener.set_nonblocking(true)?;
    let local_router = router.clone();
    rt.spawn(async move {
        match tokio::net::TcpListener::from_std(std_listener) {
            Ok(listener) => {
                tracing::info!(%addr, "Hearth Fit Vault local HTTP server listening");
                let _ = axum::serve(listener, local_router).await;
            }
            Err(err) => tracing::error!(%addr, %err, "failed to convert local vault listener"),
        }
    });

    // Outbound Hearth Fit account control-plane tunnel (activates once locally confirmed).
    {
        let acct_router = router.clone();
        let acct_state = state.clone();
        let acct_shutdown = shutdown_rx.clone();
        rt.spawn(async move {
            run_account_tunnel_with_shutdown(acct_router, acct_state, acct_shutdown).await;
        });
    }

    // Legacy outbound Cloudflare VaultRelayDO tunnel (preserved for existing paired phones).
    if !lan_only {
        if let Some(relay_url) = relay_override.or(cfg.relay_url) {
            if let Some(tok) = paths.load_relay_token()? {
                let tunnel_router = router.clone();
                let tunnel_state = state.clone();
                let legacy_shutdown = shutdown_rx.clone();
                rt.spawn(async move {
                    run_tunnel_with_shutdown(
                        relay_url,
                        tok.to_string(),
                        tunnel_router,
                        tunnel_state,
                        legacy_shutdown,
                    )
                    .await;
                });
            }
        }
    }

    let mut event_loop = EventLoopBuilder::<GuiEvent>::with_user_event().build();
    event_loop.set_activation_policy(ActivationPolicy::Accessory);
    event_loop.set_activate_ignoring_other_apps(true);

    let proxy = event_loop.create_proxy();
    MenuEvent::set_event_handler(Some(move |ev| {
        let _ = proxy.send_event(GuiEvent::Menu(ev));
    }));

    // Refresh the macOS tray menu whenever account state, enrollment requests, or pause state changes.
    {
        let refresh_proxy = event_loop.create_proxy();
        let mut events_rx = state.events_tx.subscribe();
        rt.spawn(async move {
            while let Ok(evt) = events_rx.recv().await {
                if matches!(
                    evt.event.as_str(),
                    "account_state_changed"
                        | "ai_keys_changed"
                        | "device_paired"
                        | "device_revoked"
                        | "vault_pause_changed"
                ) {
                    let _ = refresh_proxy.send_event(GuiEvent::RefreshMenu);
                }
            }
        });
    }

    let dashboard_url = format!("http://127.0.0.1:{port}/#token={}", state.owner_token);
    let dashboard_url_win = if first_run {
        format!("{dashboard_url}&welcome=1")
    } else {
        dashboard_url.clone()
    };
    let panel_account = state.account.clone();
    let mut tray_icon: Option<TrayIcon> = None;
    let mut ui_window: Option<UiWindow> = None;
    let mut snapshot = build_menu_snapshot(&state, port);

    let open_window = move |target: &EventLoopWindowTarget<GuiEvent>, ui_window: &mut Option<UiWindow>| {
        target.set_activation_policy_at_runtime(ActivationPolicy::Regular);
        if let Some(ref ui) = ui_window {
            ui.window.set_visible(true);
            ui.window.set_focus();
            return;
        }
        if let Ok(window) = WindowBuilder::new()
            .with_title("Hearth Fit Vault")
            .with_inner_size(LogicalSize::new(1120.0, 760.0))
            .with_min_inner_size(LogicalSize::new(760.0, 540.0))
            .with_theme(None)
            .build(target)
        {
            let account = panel_account.clone();
            let builder = WebViewBuilder::new()
                .with_url(&dashboard_url_win)
                .with_ipc_handler(move |request| {
                    // Never accept a URL or command from the webview.
                    if request.body() == "open-pending-link" {
                        if let Ok(status) = account.status() {
                            if let Some(link) = status.pending_link {
                                let _ = Command::new("open").arg(link.verify_url).spawn();
                            }
                        }
                    }
                });
            if let Ok(webview) = builder.build(&window) {
                window.set_visible(true);
                window.set_focus();
                *ui_window = Some(UiWindow { window, _webview: webview });
            }
        }
    };

    event_loop.run(move |event, target, control_flow| {
        *control_flow = ControlFlow::Wait;
        match event {
            Event::NewEvents(StartCause::Init) => {
                if first_run {
                    open_window(target, &mut ui_window);
                }
                if let Ok(icon) = load_tray_icon().and_then(|ic| {
                    TrayIconBuilder::new()
                        .with_menu(Box::new(snapshot.menu.clone()))
                        .with_tooltip(&snapshot.tooltip)
                        .with_icon(ic)
                        .with_icon_as_template(true)
                        .build()
                        .context("building tray icon")
                }) {
                    tray_icon = Some(icon);
                }
            }
            Event::WindowEvent { event: WindowEvent::CloseRequested, .. } => {
                if let Some(ref ui) = ui_window {
                    ui.window.set_visible(false);
                }
                target.set_activation_policy_at_runtime(ActivationPolicy::Accessory);
            }
            Event::UserEvent(GuiEvent::RefreshMenu) => {
                snapshot = build_menu_snapshot(&state, port);
                if let Some(ref tray) = tray_icon {
                    tray.set_menu(Some(Box::new(snapshot.menu.clone())));
                    let _ = tray.set_tooltip(Some(&snapshot.tooltip));
                }
            }
            Event::UserEvent(GuiEvent::Menu(ev)) => {
                let id = ev.id.0.as_str();
                if id == ID_OPEN_DASH {
                    let _ = Command::new("open").arg(&dashboard_url).spawn();
                } else if id == ID_OPEN_PANEL || id == ID_MANAGE_ACCOUNT {
                    open_window(target, &mut ui_window);
                } else if id == ID_LINK_GOOGLE {
                    let st = state.clone();
                    let rt_clone = rt.clone();
                    rt.spawn(async move {
                        match st.account.start_link().await {
                            Ok(res) => {
                                let _ = copy_to_clipboard(&res.code);
                                let _ = Command::new("open").arg(&res.verify_url).spawn();
                                st.emit_event(
                                    "account_state_changed",
                                    serde_json::json!({ "phase": "pending_link" }),
                                );
                                spawn_link_polling_task(&rt_clone, st);
                            }
                            Err(err) => {
                                tracing::warn!(error = %err, "failed to start Google account link from menu bar");
                            }
                        }
                    });
                } else if id == ID_COPY_LINK_CODE {
                    if let Some(ref code) = snapshot.pending_code {
                        let _ = copy_to_clipboard(code);
                    }
                } else if id == ID_OPEN_LINK_BROWSER {
                    if let Some(ref url) = snapshot.pending_verify_url {
                        let _ = Command::new("open").arg(url).spawn();
                    }
                } else if id == ID_CANCEL_LINK {
                    let _ = state.account.cancel_pending_link();
                    state.emit_event(
                        "account_state_changed",
                        serde_json::json!({ "phase": "unlinked" }),
                    );
                } else if id == ID_CONFIRM_ACCOUNT {
                    if state.account.confirm_local_link(None, None).is_ok() {
                        state.emit_event(
                            "account_state_changed",
                            serde_json::json!({ "phase": "active" }),
                        );
                    }
                } else if id == ID_REJECT_ACCOUNT {
                    let st = state.clone();
                    rt.spawn(async move {
                        let _ = st.account.unlink(true).await;
                        st.emit_event(
                            "account_state_changed",
                            serde_json::json!({ "phase": "unlinked" }),
                        );
                    });
                } else if let Some(request_id) = id.strip_prefix(PREFIX_APPROVE) {
                    let req_id = request_id.to_string();
                    let matching_code = snapshot.enrollment_codes.get(&req_id).cloned();
                    let st = state.clone();
                    rt.spawn(async move {
                        if let Ok(outcome) = st
                            .account
                            .approve_enrollment(&req_id, matching_code.as_deref(), "mac_vault")
                            .await
                        {
                            st.emit_event(
                                "device_paired",
                                serde_json::json!({ "device_id": outcome.device_id, "via": "mac_menu" }),
                            );
                            st.emit_event(
                                "account_state_changed",
                                serde_json::json!({ "event": "enrollment_approved", "request_id": req_id }),
                            );
                        }
                    });
                } else if let Some(request_id) = id.strip_prefix(PREFIX_DENY) {
                    let req_id = request_id.to_string();
                    let st = state.clone();
                    rt.spawn(async move {
                        if st
                            .account
                            .deny_enrollment(&req_id, "mac_vault", Some("denied_in_menu"))
                            .await
                            .is_ok()
                        {
                            st.emit_event(
                                "account_state_changed",
                                serde_json::json!({ "event": "enrollment_denied", "request_id": req_id }),
                            );
                        }
                    });
                } else if id == ID_PAUSE {
                    let next = !state.is_paused();
                    state.set_paused(next);
                } else if id == ID_COPY_KEY {
                    let _ = copy_to_clipboard(master_hex.as_str());
                } else if id == ID_OPEN_DATA {
                    let _ = Command::new("open").arg(&paths.root).spawn();
                } else if id == ID_LOGIN {
                    let next = !is_launch_at_login_enabled();
                    let _ = set_launch_at_login(next);
                    snapshot = build_menu_snapshot(&state, port);
                    if let Some(ref tray) = tray_icon {
                        tray.set_menu(Some(Box::new(snapshot.menu.clone())));
                    }
                } else if id == ID_QUIT {
                    let _ = shutdown_tx.send(true);
                    drop(tray_icon.take());
                    *control_flow = ControlFlow::Exit;
                }
            }
            _ => {}
        }
    });
}
