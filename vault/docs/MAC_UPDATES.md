# Mac Vault updates

Install the first updater-enabled, signed `Hearth Fit Vault.app` manually. The menu bar app checks GitHub at launch and every 24 hours. Choose **Stable updates** or **Pre-release updates** on the Mac. With no saved choice, versions before 1.0 default to Pre-release. Pre-release includes stable releases. Starting with 0.2.4, scheduled checks download, verify and install newer signed versions on the selected channel. The updater waits for a minute without uploads after launch or the last phone write, and for active imports and indexing to finish. It checks again after staging and before exchanging bundles. A failed release is skipped on subsequent automatic checks after rollback. A manual install can retry it.

### Moving from 0.2.3

Use the 0.2.4 DMG for this last manual install. Quit Hearth Fit Vault, replace the app in Applications, and reopen it. Leave the data directory untouched. Skip both update buttons in 0.2.3. Its launcher can exchange the bundle before the supervisor has started, leaving Vault offline. Automatic installation starts with the next signed release after 0.2.4.

The Mac sends its channel, installed version and available version over a separate outbound `/api/v1/vaults/self/updates` socket while the link is active. It accepts only `{"type":"trigger_update"}`. Changing the offer during the install check requires another click. Unlinking invalidates an outstanding web request.

### Moving from 0.2.2

Install 0.2.3 manually from the DMG. Version 0.2.2 passes an inline
requirement to `codesign -R` without the required leading `=`. macOS
interprets it as a filename and stops before the bundle swap. Both the
web trigger and the local menu use this path. Quit the app and replace
only the app bundle. Keep the existing Vault data and pairing.

## Release procedure

1. Increase the workspace version in `vault/Cargo.toml` and refresh the lockfile. Use strict `X.Y.Z` versions even for pre-releases. Every build needs a newer version. The updater ignores legacy milestone tags.
2. Build the Mac binary with `--features gui,keychain` and package it with `vault/scripts/package-macos-vault.sh` using the same version and the built web UI. Use a disposable copy of the app for signing.
3. Run `vault/scripts/prepare-macos-update.sh "/path/to/Hearth Fit Vault.app" arm64 dist` with the Developer ID Application identity in `SIGN_ID` and the notarization environment required by `notarize-macos.sh`. For Intel, use `x86_64`. This signs with the hardened runtime and timestamp, notarizes, staples and archives the app.
4. From the repository root run `node vault/scripts/sign-vault-update.mjs vault-vX.Y.Z pre-release dist/macos-arm64.update` with the base64-encoded 32-byte Ed25519 seed piped directly to stdin from secure storage. Use `stable` for a full release. Keep the seed out of arguments, shell history, logs and files. The signer requires the matching public pin in `vault/crates/vault-agent/update.pub`. It extracts the archived candidate under `~/Library/Caches/HearthFitQA`, validates it and runs `scripts/qa/verify-mac-vault-upgrade.py` before signing. Keep the `vault-m5-2` baseline tag available.
5. Attach both `macos-arm64.update` and `macos-arm64.update.sig` to the matching GitHub release, likewise for Intel when supported. Set GitHub's pre-release flag consistently with the signed channel. The 96-byte sidecar is the 64-byte Ed25519 signature followed by the 32-byte SHA-256 digest of the ZIP. The signed bytes are UTF-8 `tag/filename\nchannel\n` followed by the raw digest.

## Recovery and QA

The app needs a writable install directory on a volume supporting atomic directory exchange, and access to `xcrun stapler validate`. Missing verification tools fail closed. The current and candidate bundles must have the same Developer ID team. The updater checks Gatekeeper, the stapled ticket, bundle version and smoke-test version before exchanging paths. From 0.2.4 the old process waits up to 15 seconds for the supervisor to open the pending directory before exchanging bundles. The supervisor monitors startup for up to 60 seconds and requires the new process to remain running for two seconds after readiness. The candidate reports ready after opening the vault, binding the listener and creating its tray icon. If startup fails, the supervisor exchanges the bundles back and runs the previous version. The next launch also checks for an interrupted transaction. Keep the hidden pending directory intact during recovery.

Only the bundle rolls back. A release must keep schema migrations compatible with the previous binary. The updater never restores a database snapshot over incoming phone writes.

For synthetic Mac tests, set `TMPDIR` to an isolated directory under `~/Library/Caches/HearthFitQA`, set `PULSEBRIDGE_NO_KEYCHAIN=1`, and run `cargo test --locked --manifest-path vault/Cargo.toml -p pulsebridge-vault --features gui,keychain` with Node available. Tests use disposable keys and bundles. Before distribution, verify the actual Developer ID artifact on a disposable Mac and exercise the web trigger and phone reconnection against staging.

For the coordinated first release, publish the notarized Apple silicon
installer as `Hearth-Fit-Vault-0.2.2-build4-arm64.dmg` on the
`vault-v0.2.2` tag before rolling out the account hub's download link.
The one-time installer and the signed updater archive are separate assets.
Do not promote the hub if the public installer is missing.


### Local signed update regression

Use a logged-in Mac with two trusted, notarized archives for the same
architecture and team. The current app must match the workspace version.
Use a newer disposable build for the second archive. From the repo root run

```sh
export VAULT_CURRENT_ARCHIVE=/absolute/path/current/macos-arm64.update
export VAULT_NEXT_ARCHIVE=/absolute/path/next/macos-arm64.update
export VAULT_NEXT_VERSION=0.2.4
cargo test --locked --manifest-path vault/Cargo.toml -p pulsebridge-vault \
  --features gui,keychain --lib signed_update_installs_and_relaunches -- --ignored
```

Only release metadata and downloads are supplied locally. The test rejects
a second Ed25519 signer, then verifies a disposable signature and digest.
It stages the candidate, checks both Developer ID signatures and the team,
validates Gatekeeper and stapling, and performs the real atomic exchange.
The current app supervises the trial launch against a temporary demo database
under the QA cache. The test checks readiness, cleanup and the installed
version. Do not publish the test build or sign its descriptor with the
distribution key. Run the release signer separately on the real candidate.
