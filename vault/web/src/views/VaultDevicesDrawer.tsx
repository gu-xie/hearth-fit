import { GoogleSignIn } from "./GoogleSignIn";
import { useState } from "react";
import { SourceMark } from "../components/SourceMark";
import type {
  AccountStatusResponse,
  AiKeyMetadata,
  DevicesResponse,
  DiagnosticsResponse,
  RevokeDeviceOutcome,
  VaultHealth,
} from "../types";

interface VaultDevicesDrawerProps {
  open: boolean;
  health: VaultHealth | null;
  devices: DevicesResponse | null;
  diagnostics: DiagnosticsResponse | null;
  accountStatus: AccountStatusResponse | null;
  aiKeys: AiKeyMetadata[];
  onClose: () => void;
  refreshAccount: () => Promise<void>;
  onSaveAiKey: (provider: string, apiKey: string) => Promise<void>;
  onDeleteAiKey: (provider: string) => Promise<void>;
  onTogglePause: (paused: boolean) => Promise<void>;
  onRevokeDevice: (id: string) => Promise<RevokeDeviceOutcome>;
  onUnlinkAccount: () => Promise<void>;
  onSignOutEverywhere: () => Promise<void>;
  onDrainRevocations: () => Promise<void>;
}

export function VaultDevicesDrawer({
  open,
  health,
  devices,
  diagnostics,
  accountStatus,
  aiKeys,
  onClose,
  refreshAccount,
  onSaveAiKey,
  onDeleteAiKey,
  onTogglePause,
  onRevokeDevice,
  onUnlinkAccount,
  onSignOutEverywhere,
  onDrainRevocations,
}: VaultDevicesDrawerProps) {
  const [busy, setBusy] = useState(false);
  const [accountNotice, setAccountNotice] = useState<string | null>(null);
  const [confirmAction, setConfirmAction] = useState<"unlink" | "sign_out_everywhere" | null>(null);
  const [aiKeyInput, setAiKeyInput] = useState("");
  const [aiKeyNotice, setAiKeyNotice] = useState<string | null>(null);

  if (!open) return null;

  const linkedAccount = accountStatus?.linked_account ?? null;

  return (
    <div
      className="drawer-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label="Mac mini Vault & Devices"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div className="drawer-panel">
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
          <div>
            <h2 className="card-title">Mac mini Privacy Vault</h2>
            <p className="card-subtitle">
              SQLCipher AES-256 · macOS Keychain {health?.keychain_active ? "Active" : "Fallback"} · v
              {health?.version ?? "0.2.0"}
            </p>
          </div>
          <button type="button" className="btn sm" onClick={onClose}>
            Close
          </button>
        </div>

        <div className="card" style={{ padding: 14 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
            <div>
              <div style={{ fontWeight: 600 }}>{health?.paused ? "Sync Paused" : "Sync Active"}</div>
              <div className="card-subtitle">
                Relay mode: {health?.relay.mode ?? "local"} · {devices?.verified_keys_count ?? 0} verified E2EE keys
              </div>
            </div>
            <button
              type="button"
              className="btn sm"
              disabled={busy}
              data-testid="vault-pause-btn"
              onClick={() => {
                setBusy(true);
                void onTogglePause(!(health?.paused ?? false)).finally(() => setBusy(false));
              }}
            >
              {health?.paused ? "Resume Sync" : "Pause Sync"}
            </button>
          </div>
        </div>

        {accountStatus && (
          <div className="card" style={{ padding: 14 }} data-testid="google-account-card">
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
              <div>
                <div style={{ fontWeight: 600 }}>{linkedAccount ? "This account’s vault" : "Google account"}</div>
                <p className="card-subtitle">Phones signed in with this account sync automatically.</p>
              </div>
              {accountStatus.phase === "active" && (
                <span className="pill" data-testid="account-connection-badge">
                  {accountStatus.control_plane_connection}
                </span>
              )}
            </div>

            {accountNotice && (
              <div className="card-subtitle" style={{ marginTop: 8 }} data-testid="account-notice">
                {accountNotice}
              </div>
            )}

            {accountStatus.phase !== "active" ? (
              <>
                {accountStatus.phase === "replaced" && <p role="alert">Your account now uses a different vault. Data on this Mac is safe.</p>}
                <GoogleSignIn status={accountStatus} refresh={refreshAccount} />
              </>
            ) : linkedAccount ? (
              <div style={{ marginTop: 10 }}>
                <div className="card-subtitle" style={{ marginBottom: 8 }}>
                  Linked to <strong data-testid="active-account-email">{linkedAccount.email}</strong> · Credential in{" "}
                  {linkedAccount.stored_in_keychain ? "macOS Keychain" : "0600 Vault Store"}
                </div>

                {accountStatus.pending_revocations_count > 0 && (
                  <div
                    style={{
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      gap: 8,
                      marginBottom: 8,
                    }}
                    data-testid="pending-revocations-banner"
                  >
                    <span className="card-subtitle">
                      {accountStatus.pending_revocations_count} offline revocation(s) queued for control plane sync
                    </span>
                    <button
                      type="button"
                      className="btn sm"
                      disabled={busy}
                      onClick={() => {
                        setBusy(true);
                        void onDrainRevocations().finally(() => setBusy(false));
                      }}
                    >
                      Retry Sync
                    </button>
                  </div>
                )}

                {confirmAction === null ? (
                  <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                    <button
                      type="button"
                      className="btn sm"
                      disabled={busy}
                      data-testid="sign-out-everywhere-open-btn"
                      onClick={() => setConfirmAction("sign_out_everywhere")}
                    >
                      Sign Out Everywhere
                    </button>
                    <button
                      type="button"
                      className="btn sm danger"
                      disabled={busy}
                      data-testid="unlink-account-open-btn"
                      onClick={() => setConfirmAction("unlink")}
                    >
                      Unlink Google Account
                    </button>
                  </div>
                ) : (
                  <div
                    style={{
                      padding: 10,
                      borderRadius: "var(--radius-control)",
                      background: "var(--bg-elevated)",
                      border: "1px solid var(--border-strong)",
                    }}
                    data-testid="destructive-account-confirm-box"
                  >
                    <p className="card-subtitle" style={{ margin: "0 0 8px 0" }}>
                      {confirmAction === "unlink"
                        ? "Unlinking stops automatic discovery and revokes account-linked phones (they will need to pair again). Manually paired phones and local health data stay untouched."
                        : "Signing out everywhere ends all web and phone sessions and revokes account-linked phones. Manually paired phones stay unaffected."}
                    </p>
                    <div style={{ display: "flex", gap: 8 }}>
                      <button
                        type="button"
                        className="btn sm danger"
                        disabled={busy}
                        data-testid="confirm-destructive-account-btn"
                        onClick={() => {
                          setBusy(true);
                          const action = confirmAction === "unlink" ? onUnlinkAccount() : onSignOutEverywhere();
                          void action
                            .then(() => {
                              setConfirmAction(null);
                              setAccountNotice(
                                confirmAction === "unlink"
                                  ? "Google account unlinked. Local health data preserved."
                                  : "Signed out everywhere; account-linked phones revoked.",
                              );
                            })
                            .finally(() => setBusy(false));
                        }}
                      >
                        {confirmAction === "unlink" ? "Confirm Unlink" : "Confirm Sign Out Everywhere"}
                      </button>
                      <button
                        type="button"
                        className="btn sm"
                        disabled={busy}
                        onClick={() => setConfirmAction(null)}
                      >
                        Cancel
                      </button>
                    </div>
                  </div>
                )}
              </div>
            ) : null}
          </div>
        )}

        <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          <div style={{ fontWeight: 600 }}>Paired Devices</div>
          {!devices?.devices.length && <p className="card-subtitle">No phones connected.</p>}
          {(devices?.devices ?? []).map((dev) => (
            <div
              key={dev.id}
              className={`card ${dev.revoked ? "revoked-card" : ""}`}
              style={{ padding: 14 }}
            >
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "flex-start", gap: 8 }}>
                <div>
                  <div style={{ fontWeight: 600, display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
                    <span>
                      {dev.display_name} {dev.watch_name ? `· ${dev.watch_name}` : ""}
                    </span>
                    {!dev.revoked && (
                      <span className="pill" style={{ fontSize: 11 }}>
                        {dev.account_linked ? "Account-linked" : "Previously paired"}
                      </span>
                    )}
                  </div>
                  <div className="card-subtitle">
                    {dev.ecosystem === "ios" ? "iOS" : "Android"}
                    {dev.linked_at && <> · Linked {new Date(dev.linked_at).toLocaleString()}</>}
                  </div>
                  <div className="card-subtitle" style={{ marginTop: 4, color: "var(--text-secondary)" }}>
                    {dev.revoked
                      ? "Revoked — future sync blocked (HTTP 403); existing health records remain intact."
                      : "End-to-end encrypted sync."}
                  </div>
                </div>
                {dev.revoked ? (
                  <span className="pill error">Revoked</span>
                ) : (
                  <SourceMark source={dev.ecosystem === "ios" ? "apple" : "fitbit"} />
                )}
              </div>
              <div style={{ marginTop: 10, display: "flex", justifyContent: "flex-end" }}>
                {!dev.revoked ? (
                  <button
                    type="button"
                    className="btn sm danger"
                    disabled={busy}
                    onClick={() => {
                      setBusy(true);
                      void onRevokeDevice(dev.id)
                        .then((res) => {
                          if (res?.queued_for_retry) {
                            setAccountNotice(
                              "Device revoked locally; control plane offline — session revocation queued for retry.",
                            );
                          }
                        })
                        .finally(() => setBusy(false));
                    }}
                  >
                    Revoke Access
                  </button>
                ) : null}
              </div>
            </div>
          ))}
        </div>

        <div className="card" style={{ padding: 14 }} data-testid="ai-provider-keys-card">
          <div style={{ fontWeight: 600, marginBottom: 4 }}>AI Provider Keys (Live Coach)</div>
          <p className="card-subtitle" style={{ marginTop: 0, marginBottom: 10 }}>
            Stored in macOS Keychain on this Mac (never in SQLCipher, exports, or the account server). Paired phones
            receive a 7-day cache over E2EE v2.
          </p>
          {(aiKeys.length > 0
            ? aiKeys
            : [
                {
                  provider: "gemini",
                  display_name: "Google Gemini",
                  configured: false,
                  last4: null,
                  updated_at: null,
                  revision: 0,
                  stored_in_keychain: false,
                },
              ]
          ).map((entry) => (
            <div
              key={entry.provider}
              style={{
                padding: 12,
                borderRadius: "var(--radius-control)",
                background: "var(--bg-elevated)",
                border: "1px solid var(--border-strong)",
                marginBottom: 10,
              }}
              data-testid={`ai-key-row-${entry.provider}`}
            >
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
                <div>
                  <div style={{ fontWeight: 600 }}>{entry.display_name}</div>
                  <div className="card-subtitle" data-testid={`ai-key-meta-${entry.provider}`}>
                    {entry.configured ? (
                      <>
                        Set · ending <span className="mono">••••{entry.last4 ?? ""}</span>
                        {entry.updated_at ? ` · Updated ${entry.updated_at}` : ""}
                      </>
                    ) : (
                      <>
                        Not set{entry.updated_at ? ` · Removed ${entry.updated_at}` : ""}
                      </>
                    )}
                  </div>
                </div>
                <span
                  className={`pill ${entry.configured ? "" : "attention"}`}
                  data-testid={`ai-key-status-${entry.provider}`}
                >
                  {entry.configured ? "Set" : "Not set"}
                </span>
              </div>

              {entry.provider === "gemini" && (
                <form
                  style={{ display: "flex", gap: 8, marginTop: 10, flexWrap: "wrap" }}
                  onSubmit={(e) => {
                    e.preventDefault();
                    const trimmed = aiKeyInput.trim();
                    if (!trimmed) return;
                    setBusy(true);
                    setAiKeyNotice(null);
                    setAiKeyInput("");
                    void onSaveAiKey("gemini", trimmed)
                      .then(() => {
                        setAiKeyNotice("Gemini key saved in Mac vault. Paired phones will update on their next sync.");
                      })
                      .catch((err) => {
                        setAiKeyNotice(err instanceof Error ? err.message : "Failed to save AI key.");
                      })
                      .finally(() => setBusy(false));
                  }}
                >
                  <input
                    type="password"
                    autoComplete="off"
                    value={aiKeyInput}
                    onChange={(e) => setAiKeyInput(e.target.value)}
                    placeholder={entry.configured ? "Enter new Gemini API key to rotate" : "Enter Gemini API key"}
                    data-testid="ai-key-gemini-input"
                    style={{
                      flex: 1,
                      minWidth: 180,
                      padding: "6px 10px",
                      borderRadius: "var(--radius-control)",
                      border: "1px solid var(--border-strong)",
                      background: "var(--bg-input)",
                    }}
                  />
                  <button
                    type="submit"
                    className="btn sm primary"
                    disabled={busy || aiKeyInput.trim().length === 0}
                    data-testid="ai-key-gemini-save-btn"
                  >
                    {entry.configured ? "Rotate Key" : "Save Key"}
                  </button>
                  {entry.configured && (
                    <button
                      type="button"
                      className="btn sm danger"
                      disabled={busy}
                      data-testid="ai-key-gemini-delete-btn"
                      onClick={() => {
                        setBusy(true);
                        setAiKeyNotice(null);
                        setAiKeyInput("");
                        void onDeleteAiKey("gemini")
                          .then(() => {
                            setAiKeyNotice("Gemini key removed. Paired phones will clear their cache on next sync.");
                          })
                          .catch((err) => {
                            setAiKeyNotice(err instanceof Error ? err.message : "Failed to remove AI key.");
                          })
                          .finally(() => setBusy(false));
                      }}
                    >
                      Remove
                    </button>
                  )}
                </form>
              )}
            </div>
          ))}
          {aiKeyNotice && (
            <div className="card-subtitle" data-testid="ai-key-notice">
              {aiKeyNotice}
            </div>
          )}
        </div>

        <div className="card" style={{ padding: 14 }}>
          <div style={{ fontWeight: 600, marginBottom: 8 }}>
            Recent Vault Audit Log ({diagnostics?.outbox_pending ?? 0} outbox pending)
          </div>
          <div style={{ display: "flex", flexDirection: "column", gap: 6, maxHeight: 220, overflowY: "auto" }}>
            {(diagnostics?.logs ?? []).slice(0, 12).map((entry) => (
              <div key={entry.id} style={{ fontSize: 12, color: "var(--text-secondary)" }}>
                <span className="mono" style={{ color: "var(--text-muted)" }}>
                  [{entry.category}]
                </span>{" "}
                {entry.message}
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}
