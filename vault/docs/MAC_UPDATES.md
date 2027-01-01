# Mac Vault updates

Install the first updater-enabled, signed `Hearth Fit Vault.app` manually. The menu bar app checks GitHub at launch and every 24 hours. Choose **Stable updates** or **Pre-release updates** on the Mac. With no saved choice, versions before 1.0 default to Pre-release. Pre-release includes stable releases. Only **Install update** or an authenticated web trigger starts an installation.

The Mac sends its channel, installed version and available version over a separate outbound `/api/v1/vaults/self/updates` socket while the link is active. It accepts only `{"type":"trigger_update"}`. Changing the offer during the install check requires another click. Unlinking invalidates an outstanding web request.

## Release procedure

1. Increase the workspace version in `vault/Cargo.toml` and refresh the lockfile. Use strict `X.Y.Z` versions even for pre-releases. Every build needs a newer version. The updater ignores legacy milestone tags.
2. Build the Mac binary with `--features gui,keychain` and package it with `vault/scripts/package-macos-vault.sh` using the same version and the built web UI. Use a disposable copy of the app for signing.
3. Run `vault/scripts/prepare-macos-update.sh "/path/to/Hearth Fit Vault.app" arm64 dist` with the Developer ID Application identity in `SIGN_ID` and the notarization environment required by `notarize-macos.sh`. For Intel, use `x86_64`. This signs with the hardened runtime and timestamp, notarizes, staples and archives the app.
4. From the repository root run `node vault/scripts/sign-vault-update.mjs vault-vX.Y.Z pre-release dist/macos-arm64.update` with the base64-encoded 32-byte Ed25519 seed piped directly to stdin from secure storage. Use `stable` for a full release. Keep the seed out of arguments, shell history, logs and files. The signer requires the matching public pin in `vault/crates/vault-agent/update.pub`. It extracts the archived candidate under `~/Library/Caches/HearthFitQA`, validates it and runs `scripts/qa/verify-mac-vault-upgrade.py` before signing. Keep the `vault-m5-2` baseline tag available.
5. Attach both `macos-arm64.update` and `macos-arm64.update.sig` to the matching GitHub release, likewise for Intel when supported. Set GitHub's pre-release flag consistently with the signed channel. The 96-byte sidecar is the 64-byte Ed25519 signature followed by the 32-byte SHA-256 digest of the ZIP. The signed bytes are UTF-8 `tag/filename\nchannel\n` followed by the raw digest.

## Recovery and QA

The app needs a writable install directory on a volume supporting atomic directory exchange, and access to `xcrun stapler validate`. Missing verification tools fail closed. The current and candidate bundles must have the same Developer ID team. The updater checks Gatekeeper, the stapled ticket, bundle version and smoke-test version before exchanging paths. The previous binary supervises startup for up to 60 seconds. The candidate reports ready after opening the vault, binding the listener and creating its tray icon. If startup fails, the supervisor exchanges the bundles back and runs the previous version. The next launch also checks for an interrupted transaction. Keep the hidden pending directory intact during recovery.

Only the bundle rolls back. A release must keep schema migrations compatible with the previous binary. The updater never restores a database snapshot over incoming phone writes.

For synthetic Mac tests, set `TMPDIR` to an isolated directory under `~/Library/Caches/HearthFitQA`, set `PULSEBRIDGE_NO_KEYCHAIN=1`, and run `cargo test --locked --manifest-path vault/Cargo.toml -p pulsebridge-vault --features gui,keychain` with Node available. Tests use disposable keys and bundles. Before distribution, verify the actual Developer ID artifact on a disposable Mac and exercise the web trigger and phone reconnection against staging.

For the coordinated first release, publish the notarized Apple silicon
installer as `Hearth-Fit-Vault-0.2.2-build4-arm64.dmg` on the
`vault-v0.2.2` tag before rolling out the account hub's download link.
The one-time installer and the signed updater archive are separate assets.
Do not promote the hub if the public installer is missing.
