//! `pulsebridge-vault` CLI, headless server daemon, and macOS Menu Bar app entrypoint.

use anyhow::{bail, Context, Result};
use pulsebridge_core::db::Database;
use pulsebridge_server::{build_router, seed_canonical_scenario, AppState};
use pulsebridge_vault::storage::{default_data_dir, VaultPaths};
use pulsebridge_vault::tunnel::run_tunnel_with_shutdown;
use std::path::PathBuf;
use tokio::sync::watch;

fn print_usage() {
    println!(
        "pulsebridge-vault {} — PulseBridge Privacy Vault (SQLCipher + E2EE + Menu Bar)

USAGE:
  pulsebridge-vault run [--port 8787] [--bind 127.0.0.1] [--demo] [--data-dir PATH] [--static-dir PATH] [--relay-url wss://...] [--relay-token TOKEN]
  pulsebridge-vault --gui [--port 8787] [--demo] [--data-dir PATH] [--static-dir PATH] [--relay-url wss://...]
  pulsebridge-vault status [--data-dir PATH]
  pulsebridge-vault export-recovery-key [--data-dir PATH]
  pulsebridge-vault backup --out DIR [--data-dir PATH]
  pulsebridge-vault --smoke-test",
        env!("CARGO_PKG_VERSION")
    );
}

struct Opts {
    command: String,
    port: Option<u16>,
    bind: String,
    demo: bool,
    data_dir: Option<PathBuf>,
    static_dir: Option<PathBuf>,
    relay_url: Option<String>,
    relay_token: Option<String>,
    out_dir: Option<PathBuf>,
}

fn default_cmd() -> String {
    #[cfg(all(feature = "gui", target_os = "macos"))]
    {
        "gui".to_string()
    }
    #[cfg(not(all(feature = "gui", target_os = "macos")))]
    {
        "run".to_string()
    }
}

fn parse_args() -> Result<Opts> {
    let mut args = std::env::args()
        .skip(1)
        .filter(|a| !a.starts_with("-psn_"))
        .peekable();

    let command = match args.peek().map(String::as_str) {
        None => default_cmd(),
        Some("--gui") => {
            args.next();
            "gui".to_string()
        }
        Some("--smoke-test") => {
            args.next();
            "smoke-test".to_string()
        }
        Some("-h" | "--help") => "help".to_string(),
        Some(_) => args.next().unwrap_or_else(default_cmd),
    };

    let mut opts = Opts {
        command,
        port: None,
        bind: "127.0.0.1".to_string(),
        demo: false,
        data_dir: None,
        static_dir: None,
        relay_url: None,
        relay_token: None,
        out_dir: None,
    };

    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--port" => opts.port = Some(args.next().context("missing --port")?.parse()?),
            "--bind" => opts.bind = args.next().context("missing --bind")?,
            "--demo" => opts.demo = true,
            "--data-dir" => opts.data_dir = Some(PathBuf::from(args.next().context("missing --data-dir")?)),
            "--static-dir" => opts.static_dir = Some(PathBuf::from(args.next().context("missing --static-dir")?)),
            "--relay-url" => opts.relay_url = Some(args.next().context("missing --relay-url")?),
            "--relay-token" => opts.relay_token = Some(args.next().context("missing --relay-token")?),
            "--out" => opts.out_dir = Some(PathBuf::from(args.next().context("missing --out")?)),
            "-h" | "--help" => {
                opts.command = "help".to_string();
                return Ok(opts);
            }
            other => bail!("unknown argument: {other}"),
        }
    }
    Ok(opts)
}

async fn cmd_run(paths: VaultPaths, opts: Opts) -> Result<()> {
    paths.ensure_dir()?;
    let cfg = paths.load_config()?;
    let port = opts.port.unwrap_or(cfg.local_port);
    let (master_key, _, keychain_active) = paths.load_or_create_master_key()?;

    let mut db = if opts.demo && opts.data_dir.is_none() {
        Database::open_in_memory(&master_key)?
    } else {
        Database::open_file(&paths.db_path, &master_key)?
    };
    if opts.demo {
        seed_canonical_scenario(&mut db)?;
    }

    let resolved_static = opts.static_dir.or_else(|| {
        let exe = std::env::current_exe().ok()?;
        let bundled = exe.parent()?.parent()?.join("Resources").join("web");
        bundled.join("index.html").exists().then_some(bundled)
    });

    let state = AppState::new(
        db,
        &master_key,
        if opts.demo && opts.data_dir.is_none() {
            None
        } else {
            Some(paths.db_path.clone())
        },
        resolved_static,
        keychain_active,
    )?;
    let router = build_router(state.clone());

    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    if let Some(relay_url) = opts.relay_url.or(cfg.relay_url) {
        let token = opts
            .relay_token
            .or_else(|| paths.load_relay_token().ok().flatten().map(|z| z.to_string()));
        if let Some(tok) = token {
            let tunnel_router = router.clone();
            let tunnel_state = state.clone();
            tokio::spawn(async move {
                run_tunnel_with_shutdown(relay_url, tok, tunnel_router, tunnel_state, shutdown_rx)
                    .await;
            });
        }
    }

    let addr = format!("{}:{port}", opts.bind);
    let listener = tokio::net::TcpListener::bind(&addr)
        .await
        .with_context(|| format!("binding {addr}"))?;
    tracing::info!(%addr, demo = opts.demo, "PulseBridge Vault listening");
    axum::serve(listener, router)
        .with_graceful_shutdown(async move {
            let _ = tokio::signal::ctrl_c().await;
            let _ = shutdown_tx.send(true);
        })
        .await?;
    Ok(())
}

fn main() -> Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "pulsebridge_vault=info,pulsebridge_server=info".into()),
        )
        .init();

    let opts = parse_args()?;
    let paths = VaultPaths::new(opts.data_dir.clone().unwrap_or_else(default_data_dir));

    match opts.command.as_str() {
        "smoke-test" => {
            println!("pulsebridge-vault {} ok", env!("CARGO_PKG_VERSION"));
            Ok(())
        }
        "gui" => {
            #[cfg(all(feature = "gui", target_os = "macos"))]
            {
                pulsebridge_vault::gui::run_gui(
                    paths,
                    opts.port,
                    opts.demo,
                    opts.static_dir,
                    opts.relay_url,
                )
            }
            #[cfg(not(all(feature = "gui", target_os = "macos")))]
            {
                bail!("GUI mode requires macOS built with `--features gui`");
            }
        }
        "run" => tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()?
            .block_on(cmd_run(paths, opts)),
        "status" => {
            let cfg = paths.load_config()?;
            println!("PulseBridge Vault {}", env!("CARGO_PKG_VERSION"));
            println!("  Data dir: {}", paths.root.display());
            println!("  Device:   {}", cfg.device_name);
            println!("  Port:     {}", cfg.local_port);
            println!("  DB ready: {}", paths.db_path.exists());
            Ok(())
        }
        "export-recovery-key" => {
            let (_, hex_key, _) = paths.load_or_create_master_key()?;
            println!("Store this 64-character SQLCipher recovery key offline:");
            println!("{}", hex_key.as_str());
            Ok(())
        }
        "backup" => {
            let out = opts.out_dir.context("missing --out DIR")?;
            let saved = paths.backup_encrypted_data(&out)?;
            println!("Encrypted backup written to {} (plaintext keys excluded)", saved.display());
            Ok(())
        }
        _ => {
            print_usage();
            Ok(())
        }
    }
}
