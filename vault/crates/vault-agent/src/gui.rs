//! Native macOS Menu Bar app (`Hearth Fit Vault`) using `tao` + `tray-icon` + `wry`.
//!
//! The native browser opens a Worker PKCE URL created by the local account service.

use crate::account_tunnel::run_account_tunnel_with_shutdown;
use crate::storage::{
    launch_agent_plist_path, render_launch_agent_plist, VaultAiKeyStore, VaultPaths,
};
use crate::tunnel::run_tunnel_with_shutdown;
use crate::update::{self, Channel};
use anyhow::{Context, Result};
use pulsebridge_core::db::Database;
use pulsebridge_server::account::AccountLinkPhase;
use pulsebridge_server::control_plane::DEFAULT_CONTROL_PLANE_URL;
use pulsebridge_server::{build_router, seed_canonical_scenario, AppState};
use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::Arc;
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
const ID_MANAGE_ACCOUNT: &str = "manage_account";
const ID_PAUSE: &str = "pause";
const ID_COPY_KEY: &str = "copy_key";
const ID_OPEN_DATA: &str = "open_data";
const ID_LOGIN: &str = "login";
const ID_QUIT: &str = "quit";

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
    tooltip: String,
    offline: bool,
}

fn load_tray_icon(offline: bool) -> Result<Icon> {
    let mut img = image::load_from_memory_with_format(TRAY_TEMPLATE_PNG, image::ImageFormat::Png)
        .context("decoding tray template icon")?
        .into_rgba8();
    let (w, h) = img.dimensions();
    if offline {
        // A diagonal cut with a transparent border stays legible as a macOS template.
        for (x, y, pixel) in img.enumerate_pixels_mut() {
            if x >= 5 && x < w - 5 && y >= 5 && y < h - 5 {
                match x.abs_diff(y) {
                    0..=2 => *pixel = image::Rgba([0, 0, 0, 255]),
                    3..=5 => pixel[3] = 0,
                    _ => {}
                }
            }
        }
    }
    Icon::from_rgba(img.into_raw(), w, h).context("building tray icon")
}

// Subscribe before the initial snapshot so an early heartbeat cannot be lost.
fn watch_account(
    state: &AppState,
    refresh: impl Fn() -> bool + Send + 'static,
) -> impl std::future::Future<Output = ()> + Send + 'static {
    let mut config = state.account.subscribe_tunnel_signal();
    let mut status = state.account.subscribe_connection_status();
    async move {
        loop {
            let changed = tokio::select! {
                result = config.changed() => result,
                result = status.changed() => result,
            };
            if changed.is_err() || !refresh() {
                break;
            }
        }
    }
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

fn build_menu_snapshot(state: &AppState, port: u16, updates: &update::Status) -> MenuSnapshot {
    let menu = Menu::new();
    let paused = state.is_paused();
    let status_label = if paused {
        "Ⅱ Sync Paused".to_string()
    } else {
        format!("✓ Hearth Fit Vault running · 127.0.0.1:{port}")
    };
    let _ = menu.append(&MenuItem::new(status_label, false, None));
    let _ = menu.append(&PredefinedMenuItem::separator());

    let mut tooltip = "Hearth Fit Vault".to_string();
    let mut offline = false;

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
                        "Local only · Google sign-in unavailable",
                        false,
                        None,
                    ));
                } else {
                    let _ = menu.append(&MenuItem::with_id(
                        MenuId::new(ID_LINK_GOOGLE),
                        "Continue with Google…",
                        true,
                        None,
                    ));
                }
            }
            AccountLinkPhase::AwaitingLocalConfirmation => {
                let _ = menu.append(&MenuItem::with_id(
                    MenuId::new(ID_LINK_GOOGLE), "Finish account setup…", true, None,
                ));
            }
            AccountLinkPhase::Active => {
                offline = acct.control_plane_connection != "connected";
                tooltip = format!("Hearth Fit Vault · {}", acct.control_plane_connection);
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
                let _ = menu.append(&MenuItem::with_id(
                    MenuId::new(ID_MANAGE_ACCOUNT),
                    "Manage Account & Devices…",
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
    let _ = menu.append(&MenuItem::new(&updates.label, false, None));
    if let Some(version) = &updates.available {
        let _ = menu.append(&MenuItem::with_id(
            MenuId::new("install_update"),
            format!("Install update {version} and restart"),
            !updates.busy,
            None,
        ));
    }
    let _ = menu.append(&MenuItem::with_id(
        MenuId::new("check_updates"),
        "Check for Updates",
        !updates.busy,
        None,
    ));
    for (id, title, channel) in [
        ("stable", "Stable updates", Channel::Stable),
        ("pre-release", "Pre-release updates", Channel::PreRelease),
    ] {
        let _ = menu.append(&CheckMenuItem::with_id(
            MenuId::new(id),
            title,
            !updates.busy && updates.channel != channel,
            updates.channel == channel,
            None,
        ));
    }
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&MenuItem::with_id(
        MenuId::new(ID_QUIT),
        "Quit Hearth Fit Vault",
        true,
        None,
    ));

    MenuSnapshot {
        menu,
        tooltip,
        offline,
    }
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
    update::startup()?;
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

    // The local sign-in callback and menu changes both update the tray.
    {
        let proxy = event_loop.create_proxy();
        rt.spawn(watch_account(&state, move || {
            proxy.send_event(GuiEvent::RefreshMenu).is_ok()
        }));
    }
    {
        let refresh_proxy = event_loop.create_proxy();
        let mut events_rx = state.events_tx.subscribe();
        rt.spawn(async move {
            while let Ok(evt) = events_rx.recv().await {
                if evt.event == "device_paired" {
                    // Never interpolate a device name or other user input into AppleScript.
                    let _ = Command::new("/usr/bin/osascript")
                        .args(["-e", r#"display notification "A phone joined your vault. Review it in Vault & Devices." with title "Hearth Fit Vault""#])
                        .status();
                }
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
    let updater = update::start(&rt, state.clone(), &paths.root);
    let mut changes = updater.status.clone();
    let refresh = event_loop.create_proxy();
    rt.spawn(async move {
        while changes.changed().await.is_ok() {
            if refresh.send_event(GuiEvent::RefreshMenu).is_err() {
                break;
            }
        }
    });
    let login_refresh = event_loop.create_proxy();
    let mut snapshot = build_menu_snapshot(&state, port, &updater.status.borrow());

    let open_window = move |target: &EventLoopWindowTarget<GuiEvent>,
                            ui_window: &mut Option<UiWindow>,
                            show_devices: bool| {
        target.set_activation_policy_at_runtime(ActivationPolicy::Regular);
        if let Some(ref ui) = ui_window {
            ui.window.set_visible(true);
            ui.window.set_focus();
            if show_devices {
                let _ = ui._webview.evaluate_script(
                    "window.dispatchEvent(new Event('hearthfit-devices'))",
                );
            }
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
            // A just-created webview can't receive menu events until React mounts.
            let url = if show_devices {
                format!("{dashboard_url_win}&devices=1")
            } else {
                dashboard_url_win.clone()
            };
            let builder = WebViewBuilder::new()
                .with_url(&url)
                .with_ipc_handler(move |request| {
                    // Never accept a URL or command from the webview.
                    if request.body() == "open-google-sign-in" {
                        if let Some(url) = account.pending_google_url() {
                            let _ = Command::new("open").arg(url).spawn();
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
                    open_window(target, &mut ui_window, false);
                }
                if let Ok(icon) = load_tray_icon(snapshot.offline).and_then(|ic| {
                    TrayIconBuilder::new()
                        .with_menu(Box::new(snapshot.menu.clone()))
                        .with_tooltip(&snapshot.tooltip)
                        .with_icon(ic)
                        .with_icon_as_template(true)
                        .build()
                        .context("building tray icon")
                }) {
                    tray_icon = Some(icon);
                    if update::ready().is_err() {
                        *control_flow = ControlFlow::Exit;
                    }
                }
            }
            Event::WindowEvent { event: WindowEvent::CloseRequested, .. } => {
                if let Some(ref ui) = ui_window {
                    ui.window.set_visible(false);
                }
                target.set_activation_policy_at_runtime(ActivationPolicy::Accessory);
            }
            Event::UserEvent(GuiEvent::RefreshMenu) => {
                snapshot = build_menu_snapshot(&state, port, &updater.status.borrow());
                if let Some(ref tray) = tray_icon {
                    tray.set_menu(Some(Box::new(snapshot.menu.clone())));
                    let updated = load_tray_icon(snapshot.offline).and_then(|icon| {
                        tray.set_icon_with_as_template(Some(icon), true)?;
                        tray.set_tooltip(Some(&snapshot.tooltip))?;
                        Ok(())
                    });
                    match updated {
                        Ok(()) => tracing::debug!("Tray updated: {}", snapshot.tooltip),
                        Err(_) => tracing::warn!("Could not refresh the menu bar icon"),
                    }
                }
            }
            Event::UserEvent(GuiEvent::Menu(ev)) => {
                let id = ev.id.0.as_str();
                if id == ID_OPEN_DASH {
                    let _ = Command::new("open").arg(&dashboard_url).spawn();
                } else if id == ID_OPEN_PANEL || id == ID_MANAGE_ACCOUNT || id == ID_LINK_GOOGLE {
                    open_window(target, &mut ui_window, id != ID_OPEN_PANEL);
                    if id == ID_LINK_GOOGLE {
                        let account = state.account.clone();
                        rt.spawn(async move {
                            if let Ok(url) = account.start_google_sign_in(false).await {
                                let _ = Command::new("open").arg(url).spawn();
                            }
                        });
                    }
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
                    let _ = login_refresh.send_event(GuiEvent::RefreshMenu);
                } else if id == "install_update" {
                    updater.install();
                } else if id == "check_updates" {
                    updater.check();
                } else if id == "stable" {
                    updater.switch(Channel::Stable);
                } else if id == "pre-release" {
                    updater.switch(Channel::PreRelease);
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

#[tokio::test(start_paused = true)]
async fn tray_refreshes_after_heartbeat_loss_and_reconnect() {
    use pulsebridge_core::db::MasterKey;
    use tokio::time::{timeout, Duration};
    let key = MasterKey::from_bytes([16; 32]);
    let db = Database::open_in_memory(&key).unwrap();
    let state = AppState::new(db, &key, None, None, false).unwrap();
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
    let task = tokio::spawn(watch_account(&state, move || tx.send(()).is_ok()));
    for status in ["connected", "reconnecting", "connected", "disconnected"] {
        state.account.set_connection_status(status);
        timeout(Duration::from_secs(1), rx.recv())
            .await
            .expect("tray did not refresh on account transition")
            .unwrap();
        assert_eq!(state.account.status().unwrap().control_plane_connection, status);
    }
    task.abort();
}
