//! Only bundles change. The data directory and Keychain never enter staging.
//! A second process, running the old binary, waits for the installing process
//! to exit. An interrupted transaction is recoverable on the next regular launch.
use super::release::Update;
use anyhow::{ensure, Context, Result};
use std::{
    env,
    ffi::CString,
    fs::{self, File},
    io::Write,
    os::unix::{
        ffi::OsStrExt,
        fs::{MetadataExt, PermissionsExt},
        process::CommandExt,
    },
    path::{Path, PathBuf},
    process::{Command, Stdio},
    time::{Duration, Instant},
};

const APP: &str = "Hearth Fit Vault.app";
const BINARY: &str = "Contents/MacOS/pulsebridge-vault";
const PENDING: &str = ".hearth-fit-vault-pending";
const WATCH: &str = "HEARTH_FIT_UPDATE_WATCH";
const WAIT_FOR_WATCH: &str = "HEARTH_FIT_WAIT_FOR_WATCH";
const TRIAL: &str = "HEARTH_FIT_UPDATE_TRIAL";

fn installed() -> Result<PathBuf> {
    let exe = env::current_exe()?;
    ensure!(
        exe.ends_with(Path::new(APP).join(BINARY)),
        "install Hearth Fit Vault.app first"
    );
    Ok(exe.ancestors().nth(3).unwrap().to_owned())
}

fn checked(command: &mut Command) -> Result<()> {
    ensure!(
        command
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()?
            .success(),
        "app validation failed"
    );
    Ok(())
}

fn verify_signature(app: &Path) -> Command {
    // codesign treats a requirement without a leading '=' as a filename.
    let requirement = include_str!("../../update.requirement").trim();
    let mut cmd = Command::new("/usr/bin/codesign");
    cmd.args(["--verify", "--deep", "--strict", "-R", requirement])
        .arg(app);
    cmd
}

fn team(app: &Path) -> Result<String> {
    checked(&mut verify_signature(app))?;
    let output = Command::new("/usr/bin/codesign")
        .args(["-dv", "--verbose=4"])
        .arg(app)
        .output()?;
    let info = String::from_utf8(output.stderr)?;
    ensure!(
        output.status.success()
            && info.contains("Authority=Developer ID Application:")
            && info.contains("runtime")
            && info.contains("Timestamp=")
    );
    let id = info
        .lines()
        .find_map(|line| line.strip_prefix("TeamIdentifier="))
        .context("missing team")?;
    ensure!(id.len() == 10 && id.bytes().all(|b| b.is_ascii_alphanumeric()));
    Ok(id.into())
}

fn check_version(app: &Path, version: &str) -> Result<()> {
    let plist = Command::new("/usr/bin/plutil")
        .args(["-extract", "CFBundleShortVersionString", "raw"])
        .arg(app.join("Contents/Info.plist"))
        .output()?;
    ensure!(plist.status.success() && String::from_utf8(plist.stdout)?.trim() == version);
    Ok(())
}

fn validate(target: &Path, app: &Path, version: &str) -> Result<()> {
    ensure!(app.canonicalize()? == app && app.join(BINARY).canonicalize()? == app.join(BINARY));
    ensure!(team(app)? == team(target)?, "unexpected signing team");
    assess_and_smoke_test(app, version, checked)
}

fn assess_and_smoke_test(
    app: &Path,
    version: &str,
    check: impl Fn(&mut Command) -> Result<()>,
) -> Result<()> {
    check(
        Command::new("/usr/sbin/spctl")
            .args(["-a", "-t", "execute"])
            .arg(app),
    )?;
    check(
        Command::new("/usr/bin/xcrun")
            .args(["stapler", "validate"])
            .arg(app),
    )?;
    check_version(app, version)?;
    let smoke = Command::new(app.join(BINARY))
        .arg("--smoke-test")
        .output()?;
    ensure!(
        smoke.status.success()
            && String::from_utf8(smoke.stdout)?.trim() == format!("pulsebridge-vault {version} ok"),
        "unexpected update version"
    );
    Ok(())
}

pub(super) fn prepare(update: &Update) -> Result<tempfile::TempDir> {
    let target = installed()?;
    stage_archive(&target, &update.download()?, &update.version)
}

fn stage_archive(target: &Path, bytes: &[u8], version: &str) -> Result<tempfile::TempDir> {
    let stage = tempfile::Builder::new()
        .permissions(fs::Permissions::from_mode(0o700))
        .prefix(".hearth-fit-")
        .tempdir_in(target.parent().unwrap())?;
    let archive = stage.path().join("update.zip");
    fs::write(&archive, bytes)?;
    checked(
        Command::new("/usr/bin/ditto")
            .args(["-x", "-k"])
            .arg(&archive)
            .arg(stage.path()),
    )?;
    fs::remove_file(archive)?;
    validate(target, &stage.path().join(APP), version)?;
    Ok(stage)
}

fn exchange(a: &Path, b: &Path) -> Result<()> {
    let a = CString::new(a.as_os_str().as_bytes())?;
    let b = CString::new(b.as_os_str().as_bytes())?;
    // SAFETY: both paths are NUL-terminated and live through the syscall.
    // Never fall back to two renames: the installed path must always exist.
    if unsafe { libc::renamex_np(a.as_ptr(), b.as_ptr(), libc::RENAME_SWAP) } != 0 {
        return Err(std::io::Error::last_os_error().into());
    }
    Ok(())
}

fn inode(path: &Path) -> Result<u64> {
    let metadata = fs::symlink_metadata(path)?;
    ensure!(metadata.is_dir());
    Ok(metadata.ino())
}

struct Transaction {
    target: PathBuf,
    dir: PathBuf,
}

impl Transaction {
    fn new(target: PathBuf) -> Self {
        let dir = target.with_file_name(PENDING);
        Self { target, dir }
    }

    fn publish(&self, stage: tempfile::TempDir) -> Result<File> {
        let lock = File::open(stage.path())?;
        lock.try_lock()?;
        let mut journal = File::create_new(stage.path().join("journal"))?;
        writeln!(
            journal,
            "{} {}",
            inode(&self.target)?,
            inode(&stage.path().join(APP))?
        )?;
        journal.sync_all()?;
        ensure!(!self.dir.try_exists()?);
        fs::rename(stage.path(), &self.dir)?;
        Ok(lock)
    }

    fn swapped(&self) -> Result<bool> {
        let journal = fs::read_to_string(self.dir.join("journal"))?;
        let installed = inode(&self.target)?;
        let staged = inode(&self.dir.join(APP))?;
        if journal == format!("{installed} {staged}\n") {
            return Ok(false);
        }
        ensure!(
            journal == format!("{staged} {installed}\n"),
            "installation changed"
        );
        Ok(true)
    }

    fn swap(&self) -> Result<()> {
        exchange(&self.target, &self.dir.join(APP))
    }

    fn cleanup(&self) -> Result<()> {
        // Detach before removing files. A crash during cleanup cannot leave
        // a half-deleted journal at the well-known recovery path.
        let tmp = tempfile::Builder::new()
            .prefix(".hearth-fit-done-")
            .tempdir_in(self.dir.parent().unwrap())?;
        fs::rename(&self.dir, tmp.path().join("done"))?;
        Ok(())
    }

    fn restore(&self) -> Result<bool> {
        let swapped = self.swapped()?;
        if swapped {
            self.swap()?;
        }
        self.cleanup()?;
        Ok(swapped)
    }

    fn restart(&self) -> Command {
        let mut cmd = Command::new(self.target.join(BINARY));
        cmd.args(env::args_os().skip(1))
            .env_remove(WATCH)
            .env_remove(WAIT_FOR_WATCH)
            .env_remove(TRIAL);
        cmd
    }

    fn trial(&self, mut cmd: Command, timeout: Duration) -> Result<()> {
        let mut child = cmd.env(TRIAL, "1").spawn()?;
        let start = Instant::now();
        let mut ready_since = None;
        while start.elapsed() < timeout {
            ensure!(child.try_wait()?.is_none(), "candidate exited");
            if self.dir.join("ready").is_file()
                && ready_since.get_or_insert_with(Instant::now).elapsed() >= Duration::from_secs(2)
            {
                return Ok(());
            }
            std::thread::sleep(Duration::from_millis(100));
        }
        let _ = child.kill();
        child.wait()?;
        anyhow::bail!("candidate did not start")
    }

    fn supervise(&self) -> Result<()> {
        // The installer owns this lock until exit, including during the swap.
        let lock = File::open(&self.dir)?;
        // Signal from the running image before its bundle can be moved.
        // Older installers do not request the handshake.
        if env::var_os(WAIT_FOR_WATCH).is_some() {
            File::create_new(self.dir.join("watching"))?;
        }
        lock.lock()?;
        if !self.dir.exists() {
            return Ok(());
        } // installer aborted
        if self.swapped()?
            && self.dir.join("launch").is_file()
            && self.trial(self.restart(), Duration::from_secs(60)).is_ok()
        {
            return self.cleanup();
        }
        self.restore()?;
        Err(self.restart().exec().into())
    }
}

pub(super) fn install(stage: tempfile::TempDir) -> Result<()> {
    let tx = Transaction::new(installed()?);
    let (_lock, _watchdog) = launch(&tx, stage, tx.restart())?;
    std::process::exit(0)
}

// Keep the lock until the installing process exits. In isolated tests the
// caller can release it explicitly and wait for the actual app supervisor.
fn launch(
    tx: &Transaction,
    stage: tempfile::TempDir,
    mut restart: Command,
) -> Result<(File, std::process::Child)> {
    // A manually replaced bundle must not be overwritten by a stale process.
    check_version(&tx.target, super::CURRENT)?;
    let lock = tx.publish(stage)?;
    let mut watchdog = match restart.env(WATCH, "1").env(WAIT_FOR_WATCH, "1").spawn() {
        Ok(child) => child,
        Err(error) => {
            tx.cleanup()?;
            return Err(error.into());
        }
    };
    // spawn() can return before macOS finishes loading the signed executable.
    // Renaming its bundle in that window can kill it before main. Never exit
    // the serving Vault unless a live supervisor has opened the journal.
    let exchange = (|| -> Result<()> {
        let start = Instant::now();
        while !tx.dir.join("watching").try_exists()? {
            ensure!(
                watchdog.try_wait()?.is_none(),
                "watchdog exited before startup"
            );
            ensure!(
                start.elapsed() < Duration::from_secs(15),
                "watchdog startup timeout"
            );
            std::thread::sleep(Duration::from_millis(10));
        }
        ensure!(
            watchdog.try_wait()?.is_none(),
            "watchdog stopped before swap"
        );
        tx.swap()?;
        File::create_new(tx.dir.join("launch"))?;
        ensure!(
            watchdog.try_wait()?.is_none(),
            "watchdog stopped during swap"
        );
        Ok(())
    })();
    if let Err(error) = exchange {
        let _ = watchdog.kill();
        let _ = watchdog.wait();
        tx.restore()?;
        return Err(error);
    }
    Ok((lock, watchdog))
}

// Runs before opening SQLCipher, acquiring credentials or binding a listener.
pub(crate) fn startup() -> Result<()> {
    let Ok(mut app) = installed() else {
        return Ok(());
    };
    if env::var_os(WATCH).is_some() {
        // Depending on timing, macOS may resolve the old executable's path
        // before or after the atomic exchange.
        if app.parent().is_some_and(|p| p.ends_with(PENDING)) {
            app = app.parent().unwrap().with_file_name(APP);
        }
        Transaction::new(app).supervise()?;
        std::process::exit(0);
    }
    let tx = Transaction::new(app);
    if !tx.dir.try_exists()? {
        return Ok(());
    }
    let meta = fs::symlink_metadata(&tx.dir)?;
    // SAFETY: geteuid has no preconditions.
    ensure!(meta.is_dir() && meta.uid() == unsafe { libc::geteuid() } && meta.mode() & 0o077 == 0);
    let lock = File::open(&tx.dir)?;
    if env::var_os(TRIAL).is_some() {
        ensure!(tx.swapped()? && tx.dir.join("launch").is_file());
        return Ok(());
    }
    lock.try_lock().context("update in progress")?;
    if tx.swapped()? && !tx.dir.join("ready").is_file() {
        ensure!(team(&tx.target)? == team(&tx.dir.join(APP))?);
        tx.restore()?;
        return Err(tx.restart().exec().into());
    }
    tx.cleanup()
}

pub(crate) fn ready() -> Result<()> {
    if env::var_os(TRIAL).is_some() {
        File::create_new(Transaction::new(installed()?).dir.join("ready"))?.sync_all()?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inline_requirement_parses_and_rejects_another_signed_binary() {
        // An unsatisfied requirement returns 3. A filename or syntax error
        // returns 1, which used to reject even correctly signed Vault apps.
        let result = verify_signature(Path::new("/usr/bin/true"))
            .output()
            .unwrap();
        assert_eq!(result.status.code(), Some(3), "{result:?}");
    }

    #[test]
    #[ignore = "requires two notarized Vault archives and a macOS desktop session"]
    fn signed_update_installs_and_relaunches() -> Result<()> {
        struct TrialGroup(i32);
        impl Drop for TrialGroup {
            fn drop(&mut self) {
                // SAFETY: only the private process group created below.
                unsafe { libc::killpg(self.0, libc::SIGTERM) };
            }
        }

        let cache =
            PathBuf::from(env::var_os("HOME").context("HOME")?).join("Library/Caches/HearthFitQA");
        fs::create_dir_all(&cache)?;
        let root = tempfile::tempdir_in(cache.canonicalize()?)?;
        let current = env::var_os("VAULT_CURRENT_ARCHIVE").context("current archive")?;
        let next = fs::read(env::var_os("VAULT_NEXT_ARCHIVE").context("next archive")?)?;
        let version = env::var("VAULT_NEXT_VERSION")?;
        let tx = Transaction::new(root.path().join(APP));
        checked(
            Command::new("/usr/bin/ditto")
                .args(["-x", "-k"])
                .arg(current)
                .arg(root.path()),
        )?;
        let before = inode(&tx.target)?;
        let offer = super::super::release::tests::signed_offer(&version, &next)?;
        assert_eq!(before, inode(&tx.target)?);
        let stage = stage_archive(&tx.target, &next, &offer.version)?;
        let expected = inode(&stage.path().join(APP))?;
        let mut restart = Command::new(tx.target.join(BINARY));
        restart
            .args(["--gui", "--lan-only", "--demo", "--port", "0", "--data-dir"])
            .arg(root.path().join("synthetic"))
            .env("PULSEBRIDGE_NO_KEYCHAIN", "1")
            .env_remove(TRIAL)
            .process_group(0)
            .stdout(Stdio::null())
            .stderr(Stdio::null());
        let (lock, mut watchdog) = launch(&tx, stage, restart)?;
        let _group = TrialGroup(watchdog.id().try_into()?);
        drop(lock);
        let start = Instant::now();
        while watchdog.try_wait()?.is_none() {
            ensure!(
                start.elapsed() < Duration::from_secs(70),
                "watchdog timeout"
            );
            std::thread::sleep(Duration::from_millis(100));
        }
        ensure!(watchdog.wait()?.success());
        ensure!(!tx.dir.exists(), "pending transaction");
        ensure!(inode(&tx.target)? == expected && expected != before);
        ensure!(root.path().join("synthetic/pulsebridge.db").is_file());
        assess_and_smoke_test(&tx.target, &version, checked)
    }

    fn fixture(root: &Path) -> (Transaction, tempfile::TempDir) {
        let stage = tempfile::tempdir_in(root).unwrap();
        for (path, value) in [(root, "old"), (stage.path(), "new")] {
            let app = path.join(APP);
            fs::create_dir_all(app.join("Contents/MacOS")).unwrap();
            fs::write(app.join("version"), value).unwrap();
            fs::write(app.join(BINARY), b"#!/bin/sh\nexit 1\n").unwrap();
            fs::set_permissions(app.join(BINARY), fs::Permissions::from_mode(0o700)).unwrap();
        }
        (Transaction::new(root.join(APP)), stage)
    }

    #[test]
    fn gatekeeper_staple_and_both_versions_are_mandatory() {
        let root = tempfile::tempdir().unwrap();
        let (_, stage) = fixture(root.path());
        let app = stage.path().join(APP);
        fs::write(app.join("Contents/Info.plist"),
            b"<plist version=\"1.0\"><dict><key>CFBundleShortVersionString</key><string>1.2.3</string></dict></plist>").unwrap();
        fs::write(
            app.join(BINARY),
            b"#!/bin/sh\necho 'pulsebridge-vault 1.2.3 ok'\n",
        )
        .unwrap();
        for rejected in ["/usr/sbin/spctl", "/usr/bin/xcrun"] {
            assert!(assess_and_smoke_test(&app, "1.2.3", |cmd| {
                ensure!(cmd.get_program() != rejected);
                Ok(())
            })
            .is_err());
        }
        assert!(assess_and_smoke_test(&app, "1.2.4", |_| Ok(())).is_err());
        assess_and_smoke_test(&app, "1.2.3", |_| Ok(())).unwrap();
        fs::write(
            app.join(BINARY),
            b"#!/bin/sh\necho 'pulsebridge-vault 1.2.2 ok'\n",
        )
        .unwrap();
        assert!(assess_and_smoke_test(&app, "1.2.3", |_| Ok(())).is_err());
    }

    #[test]
    fn unsigned_bundle_and_failed_exchange_keep_previous_install() {
        let root = tempfile::tempdir().unwrap();
        let (tx, stage) = fixture(root.path());
        assert!(validate(&tx.target, &stage.path().join(APP), "1.2.3").is_err());
        assert!(tx.swap().is_err());
        assert_eq!(fs::read(tx.target.join("version")).unwrap(), b"old");
    }

    #[test]
    fn watchdog_exiting_before_handshake_never_replaces_the_running_app() {
        let root = tempfile::tempdir().unwrap();
        let (tx, stage) = fixture(root.path());
        fs::write(tx.target.join("Contents/Info.plist"),format!(
            "<plist version=\"1.0\"><dict><key>CFBundleShortVersionString</key><string>{}</string></dict></plist>",super::super::CURRENT)).unwrap();
        let error = launch(&tx, stage, Command::new("/usr/bin/false")).unwrap_err();
        assert!(error.to_string().contains("watchdog exited before startup"));
        assert_eq!(fs::read(tx.target.join("version")).unwrap(), b"old");
        assert!(!tx.dir.exists());
    }

    #[test]
    fn failed_launch_and_timeout_roll_back() {
        for program in ["/no-such-program", "/usr/bin/false", "/bin/sleep"] {
            let root = tempfile::tempdir().unwrap();
            let (tx, stage) = fixture(root.path());
            let _lock = tx.publish(stage).unwrap();
            tx.swap().unwrap();
            let mut command = Command::new(program);
            command.arg("10");
            assert!(tx.trial(command, Duration::from_millis(250)).is_err());
            assert!(tx.restore().unwrap());
            assert_eq!(fs::read(tx.target.join("version")).unwrap(), b"old");
            assert!(!tx.dir.exists());
        }
    }

    #[test]
    fn watchdog_waits_for_readiness_or_relaunches_old_bundle() {
        const ROOT: &str = "VAULT_TEST_WATCH_ROOT";
        if let Some(root) = env::var_os(ROOT) {
            Transaction::new(Path::new(&root).join(APP))
                .supervise()
                .unwrap();
            return;
        }
        for (succeeds, early_exit) in [(false, false), (false, true), (true, false)] {
            let root = tempfile::tempdir().unwrap();
            let (tx, stage) = fixture(root.path());
            fs::write(
                tx.target.join(BINARY),
                b"#!/bin/sh\ntouch \"$VAULT_TEST_WATCH_ROOT/old-ran\"\n",
            )
            .unwrap();
            if early_exit {
                fs::write(stage.path().join(APP).join(BINARY),
                    b"#!/bin/sh\ntouch \"$VAULT_TEST_WATCH_ROOT/.hearth-fit-vault-pending/ready\"\nsleep 0.3\nexit 1\n").unwrap();
            }
            if succeeds {
                fs::write(stage.path().join(APP).join(BINARY),
                    b"#!/bin/sh\ntouch \"$VAULT_TEST_WATCH_ROOT/.hearth-fit-vault-pending/ready\"\nsleep 4\n").unwrap();
            }
            let lock = tx.publish(stage).unwrap();
            let mut watchdog = Command::new(env::current_exe().unwrap())
                .args([
                    "--exact",
                    "update::install::tests::watchdog_waits_for_readiness_or_relaunches_old_bundle",
                ])
                .env(ROOT, root.path())
                .env(WAIT_FOR_WATCH, "1")
                .stdout(Stdio::null())
                .spawn()
                .unwrap();
            let start = Instant::now();
            while !tx.dir.join("watching").is_file() {
                assert!(start.elapsed() < Duration::from_secs(10));
                std::thread::sleep(Duration::from_millis(10));
            }
            tx.swap().unwrap();
            File::create_new(tx.dir.join("launch")).unwrap();
            drop(lock);
            assert!(watchdog.wait().unwrap().success());
            assert_eq!(
                fs::read_to_string(tx.target.join("version")).unwrap(),
                if succeeds { "new" } else { "old" }
            );
            assert_eq!(root.path().join("old-ran").exists(), !succeeds);
            assert!(!tx.dir.exists());
        }
    }

    #[test]
    fn killed_installer_recovers_on_either_side_of_atomic_exchange() {
        const ROOT: &str = "VAULT_TEST_SWAP_ROOT";
        if let Some(root) = env::var_os(ROOT) {
            let (tx, stage) = fixture(Path::new(&root));
            let _lock = tx.publish(stage).unwrap();
            if env::var_os("VAULT_TEST_EXCHANGE").is_some() {
                tx.swap().unwrap();
            }
            // The test subprocess dies without running destructors.
            // SAFETY: the only signal target is this disposable child.
            unsafe {
                libc::kill(libc::getpid(), libc::SIGKILL);
            }
            unreachable!();
        }
        for swapped in [false, true] {
            let root = tempfile::tempdir().unwrap();
            let mut cmd = Command::new(env::current_exe().unwrap());
            cmd.args(["--exact","update::install::tests::killed_installer_recovers_on_either_side_of_atomic_exchange"])
                .stdout(Stdio::null()).env(ROOT,root.path());
            if swapped {
                cmd.env("VAULT_TEST_EXCHANGE", "1");
            }
            assert!(!cmd.status().unwrap().success());
            let tx = Transaction::new(root.path().join(APP));
            let lock = File::open(&tx.dir).unwrap();
            lock.try_lock().unwrap();
            assert_eq!(tx.swapped().unwrap(), swapped);
            assert_eq!(tx.restore().unwrap(), swapped);
            assert_eq!(fs::read(tx.target.join("version")).unwrap(), b"old");
        }
    }
}
