//! Native macOS Menu Bar app (`Hearth Fit Vault`) using `tao` + `tray-icon` + `wry`.

use crate::storage::{launch_agent_plist_path, render_launch_agent_plist, VaultPaths};
use crate::tunnel::run_tunnel_with_shutdown;
use anyhow::{Context, Result};
use pulsebridge_core::db::Database;
use pulsebridge_server::{build_router, seed_canonical_scenario, AppState};
use std::fs;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::io::Write;
use std::sync::Arc;
use tao::dpi::LogicalSize;
use tao::event::{Event, StartCause, WindowEvent};
use tao::event_loop::{ControlFlow, EventLoopBuilder, EventLoopWindowTarget};
use tao::platform::macos::{ActivationPolicy, EventLoopExtMacOS, EventLoopWindowTargetExtMacOS};
use tao::window::{Theme, Window, WindowBuilder};
use tokio::sync::watch;
use tray_icon::menu::{CheckMenuItem, Menu, MenuEvent, MenuItem, PredefinedMenuItem};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};
use wry::{WebView, WebViewBuilder};

static TRAY_TEMPLATE_PNG: &[u8] = include_bytes!("../assets/tray-icon-template.png");

enum GuiEvent {
    Menu(MenuEvent),
}

struct UiWindow {
    window: Window,
    _webview: WebView,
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

pub fn run_gui(
    paths: VaultPaths,
    port_override: Option<u16>,
    demo: bool,
    static_dir: Option<PathBuf>,
    relay_override: Option<String>,
) -> Result<()> {
    paths.ensure_dir()?;
    let cfg = paths.load_config()?;
    let port = port_override.unwrap_or(cfg.local_port);
    let (master_key, master_hex, keychain_active) = paths.load_or_create_master_key()?;
    let mut db = Database::open_file(&paths.db_path, &master_key)?;
    if demo {
        seed_canonical_scenario(&mut db)?;
    }
    let resolved_static = resolve_bundled_static_dir(static_dir);
    let state = AppState::new(db, &master_key, Some(paths.db_path.clone()), resolved_static, keychain_active)?;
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

    // Optional outbound Cloudflare VaultRelayDO tunnel
    if let Some(relay_url) = relay_override.or(cfg.relay_url) {
        if let Some(tok) = paths.load_relay_token()? {
            let tunnel_router = router.clone();
            let tunnel_state = state.clone();
            rt.spawn(async move {
                run_tunnel_with_shutdown(relay_url, tok.to_string(), tunnel_router, tunnel_state, shutdown_rx).await;
            });
        }
    }

    let mut event_loop = EventLoopBuilder::<GuiEvent>::with_user_event().build();
    event_loop.set_activation_policy(ActivationPolicy::Accessory);
    event_loop.set_activate_ignoring_other_apps(true);

    let proxy = event_loop.create_proxy();
    MenuEvent::set_event_handler(Some(move |ev| {
        let _ = proxy.send_event(GuiEvent::Menu(ev));
    }));

    let item_status = MenuItem::new(format!("✓ Hearth Fit Vault running · 127.0.0.1:{port}"), false, None);
    let item_open_dash = MenuItem::new("Open Hearth Fit Vault Dashboard", true, None);
    let item_open_panel = MenuItem::new("Vault Control Panel…", true, None);
    let item_pause = MenuItem::new("Pause Sync", true, None);
    let item_copy_key = MenuItem::new("Copy Recovery Key", true, None);
    let item_open_data = MenuItem::new("Open Data Folder", true, None);
    let item_login = CheckMenuItem::new("Launch at Login", true, is_launch_at_login_enabled(), None);
    let item_quit = MenuItem::new("Quit Hearth Fit Vault", true, None);

    let menu = Menu::new();
    let _ = menu.append(&item_status);
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&item_open_dash);
    let _ = menu.append(&item_open_panel);
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&item_pause);
    let _ = menu.append(&item_copy_key);
    let _ = menu.append(&item_open_data);
    let _ = menu.append(&item_login);
    let _ = menu.append(&PredefinedMenuItem::separator());
    let _ = menu.append(&item_quit);

    let dashboard_url = format!("http://127.0.0.1:{port}/#token={}", state.owner_token);
    let dashboard_url_win = dashboard_url.clone();
    let mut tray_icon: Option<TrayIcon> = None;
    let mut ui_window: Option<UiWindow> = None;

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
            .with_theme(Some(Theme::Dark))
            .build(target)
        {
            if let Ok(webview) = WebViewBuilder::new().with_url(&dashboard_url_win).build(&window) {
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
                if let Ok(icon) = load_tray_icon().and_then(|ic| {
                    TrayIconBuilder::new()
                        .with_menu(Box::new(menu.clone()))
                        .with_tooltip("Hearth Fit Vault")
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
            Event::UserEvent(GuiEvent::Menu(ev)) => {
                if ev.id == item_open_dash.id() {
                    let _ = Command::new("open").arg(&dashboard_url).spawn();
                } else if ev.id == item_open_panel.id() {
                    open_window(target, &mut ui_window);
                } else if ev.id == item_pause.id() {
                    let next = !state.is_paused();
                    state.set_paused(next);
                    item_pause.set_text(if next { "Resume Sync" } else { "Pause Sync" });
                    item_status.set_text(if next {
                        "Ⅱ Sync Paused".to_string()
                    } else {
                        format!("✓ Hearth Fit Vault running · 127.0.0.1:{port}")
                    });
                } else if ev.id == item_copy_key.id() {
                    let _ = copy_to_clipboard(master_hex.as_str());
                } else if ev.id == item_open_data.id() {
                    let _ = Command::new("open").arg(&paths.root).spawn();
                } else if ev.id == item_login.id() {
                    let next = !is_launch_at_login_enabled();
                    let _ = set_launch_at_login(next);
                    item_login.set_checked(is_launch_at_login_enabled());
                } else if ev.id == item_quit.id() {
                    let _ = shutdown_tx.send(true);
                    drop(tray_icon.take());
                    *control_flow = ControlFlow::Exit;
                }
            }
            _ => {}
        }
    });
}
