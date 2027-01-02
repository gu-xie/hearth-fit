//! `pulsebridge-vault` CLI, headless server daemon, and macOS Menu Bar app entrypoint.

use anyhow::{bail, Context, Result};
use pulsebridge_core::backup::{
    create_encrypted_migration_backup, restore_encrypted_migration_backup, PhoneSnapshotSpec,
};
use pulsebridge_core::db::Database;
use pulsebridge_core::export::write_full_vault_export_with_options;
use pulsebridge_core::migration::{
    migrate_vault_and_hearthfit_snapshots, MigrationInput, PhoneTrainingExport,
};
use pulsebridge_server::control_plane::DEFAULT_CONTROL_PLANE_URL;
use pulsebridge_server::{build_router, seed_canonical_scenario, AppState};
use pulsebridge_vault::account_tunnel::run_account_tunnel_with_shutdown;
use pulsebridge_vault::storage::{
    default_data_dir, load_recovery_key_file, VaultAiKeyStore, VaultPaths,
};
use pulsebridge_vault::tunnel::run_tunnel_with_shutdown;
use std::path::PathBuf;
use std::sync::Arc;
use tokio::sync::watch;

fn print_usage() {
    println!(
        "pulsebridge-vault {} — Hearth Fit Vault (SQLCipher + E2EE + Menu Bar)

USAGE:
  pulsebridge-vault run [--port 8787] [--bind 127.0.0.1] [--demo] [--data-dir PATH] [--static-dir PATH] [--relay-url wss://...] [--relay-token TOKEN] [--control-plane-url https://app.hearthfit.app] [--lan-only]
  pulsebridge-vault --gui [--port 8787] [--demo] [--data-dir PATH] [--static-dir PATH] [--relay-url wss://...] [--control-plane-url https://app.hearthfit.app] [--lan-only]
  pulsebridge-vault status [--data-dir PATH]
  pulsebridge-vault settings-diagnostic [--data-dir PATH] [--json]
  pulsebridge-vault export-recovery-key [--data-dir PATH]
  pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]
  pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]
  pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]
  pulsebridge-vault migrate --backup-dir DIR [--data-dir PATH] [--ios-training FILE] [--ios-reviews FILE] [--ios-review-namespace UUID] [--ios-device-id ID] [--android-training FILE] [--android-reviews FILE] [--android-review-namespace UUID] [--android-device-id ID] [--skip-backup] [--json]
  pulsebridge-vault rollback --backup-dir DIR [--data-dir PATH] [--json]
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
    control_plane_url: Option<String>,
    lan_only: bool,
    out_path: Option<PathBuf>,
    backup_dir: Option<PathBuf>,
    recovery_key_file: Option<PathBuf>,
    force: bool,
    ios_training: Option<PathBuf>,
    ios_reviews: Option<PathBuf>,
    ios_review_namespace: Option<String>,
    ios_device_id: Option<String>,
    android_training: Option<PathBuf>,
    android_reviews: Option<PathBuf>,
    android_review_namespace: Option<String>,
    android_device_id: Option<String>,
    skip_backup: bool,
    json_output: bool,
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
        control_plane_url: None,
        lan_only: false,
        out_path: None,
        backup_dir: None,
        recovery_key_file: None,
        force: false,
        ios_training: None,
        ios_reviews: None,
        ios_review_namespace: None,
        ios_device_id: None,
        android_training: None,
        android_reviews: None,
        android_review_namespace: None,
        android_device_id: None,
        skip_backup: false,
        json_output: false,
    };

    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--port" => opts.port = Some(args.next().context("missing --port")?.parse()?),
            "--bind" => opts.bind = args.next().context("missing --bind")?,
            "--demo" => opts.demo = true,
            "--data-dir" => {
                opts.data_dir = Some(PathBuf::from(args.next().context("missing --data-dir")?))
            }
            "--static-dir" => {
                opts.static_dir = Some(PathBuf::from(args.next().context("missing --static-dir")?))
            }
            "--relay-url" => opts.relay_url = Some(args.next().context("missing --relay-url")?),
            "--relay-token" => {
                opts.relay_token = Some(args.next().context("missing --relay-token")?)
            }
            "--control-plane-url" => {
                opts.control_plane_url =
                    Some(args.next().context("missing --control-plane-url")?)
            }
            "--lan-only" => opts.lan_only = true,
            "--out" => opts.out_path = Some(PathBuf::from(args.next().context("missing --out")?)),
            "--backup-dir" => {
                opts.backup_dir = Some(PathBuf::from(args.next().context("missing --backup-dir")?))
            }
            "--recovery-key-file" => {
                opts.recovery_key_file = Some(PathBuf::from(
                    args.next().context("missing --recovery-key-file")?,
                ))
            }
            "--force" => opts.force = true,
            "--ios-training" => {
                opts.ios_training = Some(PathBuf::from(
                    args.next().context("missing --ios-training")?,
                ))
            }
            "--ios-reviews" => {
                opts.ios_reviews =
                    Some(PathBuf::from(args.next().context("missing --ios-reviews")?))
            }
            "--ios-review-namespace" => {
                opts.ios_review_namespace =
                    Some(args.next().context("missing --ios-review-namespace")?)
            }
            "--ios-device-id" => {
                opts.ios_device_id = Some(args.next().context("missing --ios-device-id")?)
            }
            "--android-training" => {
                opts.android_training = Some(PathBuf::from(
                    args.next().context("missing --android-training")?,
                ))
            }
            "--android-reviews" => {
                opts.android_reviews = Some(PathBuf::from(
                    args.next().context("missing --android-reviews")?,
                ))
            }
            "--android-review-namespace" => {
                opts.android_review_namespace =
                    Some(args.next().context("missing --android-review-namespace")?)
            }
            "--android-device-id" => {
                opts.android_device_id = Some(args.next().context("missing --android-device-id")?)
            }
            "--skip-backup" => opts.skip_backup = true,
            "--json" => opts.json_output = true,
            "-h" | "--help" => {
                opts.command = "help".to_string();
                return Ok(opts);
            }
            other => bail!("unknown argument: {other}"),
        }
    }
    Ok(opts)
}

fn cmd_migrate(paths: &VaultPaths, opts: &Opts) -> Result<()> {
    paths.ensure_dir()?;
    let (master_key, _, _) = paths.load_or_create_master_key()?;

    let mut phone_specs = Vec::new();
    let mut exports = Vec::new();

    if let Some(ref ios_training) = opts.ios_training {
        phone_specs.push(PhoneSnapshotSpec {
            id: "ios-training".to_string(),
            platform: "ios".to_string(),
            kind: "training_log".to_string(),
            source_path: ios_training.clone(),
        });
        if let Some(ref ios_reviews) = opts.ios_reviews {
            phone_specs.push(PhoneSnapshotSpec {
                id: "ios-reviews".to_string(),
                platform: "ios".to_string(),
                kind: "imported_reviews".to_string(),
                source_path: ios_reviews.clone(),
            });
        }
        exports.push(PhoneTrainingExport::from_files(
            "ios",
            opts.ios_device_id
                .clone()
                .unwrap_or_else(|| "ios-phone".to_string()),
            ios_training,
            opts.ios_reviews.as_deref(),
            opts.ios_review_namespace.clone(),
        )?);
    } else if opts.ios_reviews.is_some() {
        bail!("--ios-reviews requires --ios-training");
    }

    if let Some(ref android_training) = opts.android_training {
        phone_specs.push(PhoneSnapshotSpec {
            id: "android-training".to_string(),
            platform: "android".to_string(),
            kind: "training_log".to_string(),
            source_path: android_training.clone(),
        });
        if let Some(ref android_reviews) = opts.android_reviews {
            phone_specs.push(PhoneSnapshotSpec {
                id: "android-reviews".to_string(),
                platform: "android".to_string(),
                kind: "imported_reviews".to_string(),
                source_path: android_reviews.clone(),
            });
        }
        exports.push(PhoneTrainingExport::from_files(
            "android",
            opts.android_device_id
                .clone()
                .unwrap_or_else(|| "android-phone".to_string()),
            android_training,
            opts.android_reviews.as_deref(),
            opts.android_review_namespace.clone(),
        )?);
    } else if opts.android_reviews.is_some() {
        bail!("--android-reviews requires --android-training");
    }

    let backup_manifest = if opts.skip_backup {
        None
    } else {
        let backup_dir = opts
            .backup_dir
            .as_ref()
            .context("missing --backup-dir DIR (or pass --skip-backup explicitly)")?;
        let manifest = create_encrypted_migration_backup(
            &paths.db_path,
            &master_key,
            backup_dir,
            &phone_specs,
        )?;
        Some(manifest)
    };

    // Open without auto-migrating so MigrationReport captures the exact pre-migration schema version.
    let mut db = Database::open_file_up_to_version(&paths.db_path, &master_key, 0)?;
    let input = MigrationInput {
        exports,
        explicit_links: Vec::new(),
    };
    let report = migrate_vault_and_hearthfit_snapshots(&mut db, &input)?;

    if opts.json_output {
        let payload = serde_json::json!({
            "backup": backup_manifest,
            "migration": report,
        });
        println!("{}", serde_json::to_string_pretty(&payload)?);
    } else {
        println!(
            "Migration complete: schema v{} -> v{} (inserted={}, updated={}, unchanged={})",
            report.from_schema_version,
            report.to_schema_version,
            report.total_inserted(),
            report.total_updated(),
            report.total_unchanged()
        );
        if let Some(ref b) = backup_manifest {
            println!(
                "Encrypted pre-migration backup verified (schema v{}, {} tables, {} phone snapshots)",
                b.pre_migration_state.schema_version,
                b.pre_migration_state.tables.len(),
                b.phone_snapshots.len()
            );
        }
    }
    Ok(())
}

fn cmd_backup(paths: &VaultPaths, opts: &Opts) -> Result<()> {
    let out = opts.out_path.as_ref().context("missing --out DIR")?;
    let outcome = paths.backup_encrypted_vault(out)?;
    if opts.json_output {
        let payload = serde_json::json!({
            "backup_dir": outcome.backup_dir,
            "db_filename": outcome.manifest.db_filename,
            "db_file_sha256": outcome.manifest.db_file_sha256,
            "schema_version": outcome.manifest.pre_migration_state.schema_version,
            "table_count": outcome.manifest.pre_migration_state.tables.len(),
            "config_copied": outcome.config_copied,
            "manifest": outcome.manifest,
        });
        println!("{}", serde_json::to_string_pretty(&payload)?);
    } else {
        println!(
            "Encrypted backup written to {} (schema v{}, {} tables verified, plaintext keys excluded)",
            outcome.backup_dir.display(),
            outcome.manifest.pre_migration_state.schema_version,
            outcome.manifest.pre_migration_state.tables.len()
        );
    }
    Ok(())
}

fn cmd_restore(paths: &VaultPaths, opts: &Opts) -> Result<()> {
    let backup_dir = opts
        .backup_dir
        .as_ref()
        .context("missing --backup-dir DIR")?;
    let outcome =
        paths.restore_encrypted_vault(backup_dir, opts.recovery_key_file.as_deref(), opts.force)?;
    if opts.json_output {
        let payload = serde_json::json!({
            "data_dir": paths.root,
            "backup_dir": backup_dir,
            "restored_schema_version": outcome.report.restored_schema_version,
            "verified_tables": outcome.report.verified_tables,
            "restored_phone_snapshots": outcome.report.restored_phone_snapshots,
            "config_restored": outcome.config_restored,
            "restored_state": outcome.report.restored_state,
        });
        println!("{}", serde_json::to_string_pretty(&payload)?);
    } else {
        println!(
            "Restore complete: {} (schema v{}, {} verified tables)",
            paths.root.display(),
            outcome.report.restored_schema_version,
            outcome.report.verified_tables
        );
    }
    Ok(())
}

fn cmd_export(paths: &VaultPaths, opts: &Opts) -> Result<()> {
    let out_file = opts.out_path.as_ref().context("missing --out FILE")?;
    if !paths.db_path.exists() {
        bail!(
            "Vault database does not exist at {}",
            paths.db_path.display()
        );
    }
    let master_key = match opts.recovery_key_file.as_deref() {
        Some(key_file) => load_recovery_key_file(key_file)?.0,
        None => paths.load_existing_master_key()?.0,
    };
    let db = Database::open_file_up_to_version(&paths.db_path, &master_key, 0)
        .context("opening SQLCipher vault database for full export")?;
    let exported = write_full_vault_export_with_options(&db, out_file, opts.force)?;

    // Print counts-only summary — never emit health values, workout titles, or GPS coordinates.
    if opts.json_output {
        let payload = serde_json::json!({
            "out_path": out_file,
            "format_version": exported.format_version,
            "export_kind": exported.export_kind,
            "schema_version": exported.schema_version,
            "canonical_revision": exported.canonical_revision,
            "exported_at": exported.exported_at,
            "counts": exported.counts,
        });
        println!("{}", serde_json::to_string_pretty(&payload)?);
    } else {
        println!(
            "Full vault export written to {} (format v{}, schema v{}, canonical rev {}, {} canonical workouts, {} raw workouts, {} sleep, {} HRV, {} RHR)",
            out_file.display(),
            exported.format_version,
            exported.schema_version,
            exported.canonical_revision,
            exported.canonical_workouts.len(),
            exported.raw_workouts.len(),
            exported.raw_sleep_sessions.len(),
            exported.raw_hrv_samples.len(),
            exported.raw_rhr_samples.len(),
        );
    }
    Ok(())
}

fn cmd_rollback(paths: &VaultPaths, opts: &Opts) -> Result<()> {
    let backup_dir = opts
        .backup_dir
        .as_ref()
        .context("missing --backup-dir DIR")?;
    let (master_key, _, _) = paths.load_or_create_master_key()?;
    let report = restore_encrypted_migration_backup(backup_dir, &paths.db_path, &master_key, None)?;
    if opts.json_output {
        println!("{}", serde_json::to_string_pretty(&report)?);
    } else {
        println!(
            "Rollback complete: restored schema v{} ({} verified tables, {} phone snapshots)",
            report.restored_schema_version, report.verified_tables, report.restored_phone_snapshots
        );
    }
    Ok(())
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

    let resolved_control_plane = opts
        .control_plane_url
        .or(cfg.control_plane_url.clone())
        .or_else(|| {
            std::env::var("HEARTHFIT_CONTROL_PLANE_URL")
                .ok()
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        })
        .unwrap_or_else(|| DEFAULT_CONTROL_PLANE_URL.to_string());
    let lan_only = opts.lan_only || cfg.lan_only;

    let state = AppState::with_account_config(
        db,
        &master_key,
        if opts.demo && opts.data_dir.is_none() {
            None
        } else {
            Some(paths.db_path.clone())
        },
        resolved_static,
        keychain_active,
        Arc::new(paths.clone()),
        resolved_control_plane,
        cfg.device_name.clone(),
        lan_only,
    )?
    .with_ai_key_store(Arc::new(VaultAiKeyStore::new(paths.clone())));
    let router = build_router(state.clone());

    let (shutdown_tx, shutdown_rx) = watch::channel(false);

    // Outbound account control-plane tunnel (activates automatically once Mac vault link is locally confirmed).
    {
        let acct_router = router.clone();
        let acct_state = state.clone();
        let acct_shutdown = shutdown_rx.clone();
        tokio::spawn(async move {
            run_account_tunnel_with_shutdown(acct_router, acct_state, acct_shutdown).await;
        });
    }

    // Legacy single-vault relay tunnel (preserved unchanged so existing paired phones keep syncing).
    if !lan_only {
        if let Some(relay_url) = opts.relay_url.or(cfg.relay_url) {
            let token = opts.relay_token.or_else(|| {
                paths
                    .load_relay_token()
                    .ok()
                    .flatten()
                    .map(|z| z.to_string())
            });
            if let Some(tok) = token {
                let tunnel_router = router.clone();
                let tunnel_state = state.clone();
                let legacy_shutdown = shutdown_rx.clone();
                tokio::spawn(async move {
                    run_tunnel_with_shutdown(
                        relay_url,
                        tok,
                        tunnel_router,
                        tunnel_state,
                        legacy_shutdown,
                    )
                    .await;
                });
            }
        }
    }

    let addr = format!("{}:{port}", opts.bind);
    let listener = tokio::net::TcpListener::bind(&addr)
        .await
        .with_context(|| format!("binding {addr}"))?;
    tracing::info!(%addr, demo = opts.demo, "Hearth Fit Vault listening");
    axum::serve(listener, router)
        .with_graceful_shutdown(async move {
            let _ = tokio::signal::ctrl_c().await;
            let _ = shutdown_tx.send(true);
        })
        .await?;
    Ok(())
}

fn main() -> Result<()> {
    let opts = parse_args()?;
    let paths = VaultPaths::new(opts.data_dir.clone().unwrap_or_else(default_data_dir));

    if opts.command == "settings-diagnostic" {
        // No tracing or partial output. Storage and parse errors may include private data.
        let report = paths
            .load_existing_master_key()
            .and_then(|(master, _, _)| {
                pulsebridge_core::settings_diagnostic::read(&paths.db_path, &master)
            })
            .map_err(|_| anyhow::anyhow!("Cannot read settings diagnostic from existing vault"))?;
        println!("{report}");
        return Ok(());
    }

    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "pulsebridge_vault=info,pulsebridge_server=info".into()),
        )
        .init();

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
                    opts.control_plane_url,
                    opts.lan_only,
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
            println!("Hearth Fit Vault {}", env!("CARGO_PKG_VERSION"));
            println!("  Data dir:      {}", paths.root.display());
            println!("  Device:        {}", cfg.device_name);
            println!("  Port:          {}", cfg.local_port);
            println!("  LAN-only:      {}", cfg.lan_only);
            println!(
                "  Control plane: {}",
                cfg.control_plane_url
                    .as_deref()
                    .unwrap_or(DEFAULT_CONTROL_PLANE_URL)
            );
            println!("  DB ready:      {}", paths.db_path.exists());
            Ok(())
        }
        "export-recovery-key" => {
            let (_, hex_key, _) = paths.load_or_create_master_key()?;
            println!("Store this 64-character SQLCipher recovery key offline:");
            println!("{}", hex_key.as_str());
            Ok(())
        }
        "backup" => cmd_backup(&paths, &opts),
        "restore" => cmd_restore(&paths, &opts),
        "export" => cmd_export(&paths, &opts),
        "migrate" => cmd_migrate(&paths, &opts),
        "rollback" => cmd_rollback(&paths, &opts),
        _ => {
            print_usage();
            Ok(())
        }
    }
}
