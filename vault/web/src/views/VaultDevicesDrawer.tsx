import { useEffect, useState } from "react";
import { SourceMark } from "../components/SourceMark";
import type {
  AccountStatusResponse,
  AiKeyMetadata,
  DevicesResponse,
  DiagnosticsResponse,
  RevokeDeviceOutcome,
  StartLinkResult,
  VaultHealth,
} from "../types";

interface VaultDevicesDrawerProps {
  open: boolean;
  focusPairing?: boolean;
  health: VaultHealth | null;
  devices: DevicesResponse | null;
  diagnostics: DiagnosticsResponse | null;
  accountStatus: AccountStatusResponse | null;
  aiKeys: AiKeyMetadata[];
  onClose: () => void;
  onSaveAiKey: (provider: string, apiKey: string) => Promise<void>;
  onDeleteAiKey: (provider: string) => Promise<void>;
  onTogglePause: (paused: boolean) => Promise<void>;
  onInitPairing: () => Promise<{ code: string; expires_at: string; vault_pubkey_x25519: string }>;
  onRevokeDevice: (id: string) => Promise<RevokeDeviceOutcome>;
  onStartAccountLink: () => Promise<StartLinkResult>;
  onPollAccountLink: () => Promise<void>;
  onCancelAccountLink: () => Promise<void>;
  onConfirmAccountLink: (expectedSub?: string, expectedEmail?: string) => Promise<void>;
  onApproveEnrollment: (requestId: string, matchingCode: string) => Promise<void>;
  onDenyEnrollment: (requestId: string) => Promise<void>;
  onUnlinkAccount: () => Promise<void>;
  onSignOutEverywhere: () => Promise<void>;
  onDrainRevocations: () => Promise<void>;
}

export function VaultDevicesDrawer({
  open,
  focusPairing,
  health,
  devices,
  diagnostics,
  accountStatus,
  aiKeys,
  onClose,
  onSaveAiKey,
  onDeleteAiKey,
  onTogglePause,
  onInitPairing,
  onRevokeDevice,
  onStartAccountLink,
  onPollAccountLink,
  onCancelAccountLink,
  onConfirmAccountLink,
  onApproveEnrollment,
  onDenyEnrollment,
  onUnlinkAccount,
  onSignOutEverywhere,
  onDrainRevocations,
}: VaultDevicesDrawerProps) {
  const [pairing, setPairing] = useState<{
    code: string;
    expires_at: string;
    vault_pubkey_x25519: string;
  } | null>(null);
  const [busy, setBusy] = useState(false);
  const [accountNotice, setAccountNotice] = useState<string | null>(null);
  const [confirmAction, setConfirmAction] = useState<"unlink" | "sign_out_everywhere" | null>(null);
  const [aiKeyInput, setAiKeyInput] = useState("");
  const [aiKeyNotice, setAiKeyNotice] = useState<string | null>(null);

  const isPendingLink = open && accountStatus?.phase === "pending_link";
  useEffect(() => {
    if (!isPendingLink) return;
    const id = window.setInterval(() => {
      void onPollAccountLink();
    }, 2000);
    return () => window.clearInterval(id);
  }, [isPendingLink, onPollAccountLink]);

  if (!open) return null;

  const pendingEnrollments = accountStatus?.pending_enrollments ?? [];
  const linkedAccount = accountStatus?.linked_account ?? null;
  const pendingLink = accountStatus?.pending_link ?? null;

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
      <div className="drawer-panel" data-manual-first={focusPairing}>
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
                <div style={{ fontWeight: 600 }}>Google Account &amp; Automatic Phone Pairing</div>
                <div className="card-subtitle">
                  Vault fingerprint:{" "}
                  <span className="mono" data-testid="vault-key-fingerprint">
                    {accountStatus.vault_key_fingerprint}
                  </span>
                </div>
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

            {accountStatus.lan_only ? (
              <p className="card-subtitle" style={{ marginTop: 8, marginBottom: 0 }} data-testid="lan-only-notice">
                LAN/Tailscale-only mode is enabled. Automatic account pairing requires the relay — use the manual
                5-minute pairing code below instead.
              </p>
            ) : accountStatus.phase === "unlinked" || accountStatus.phase === "replaced" ? (
              <div style={{ marginTop: 10 }}>
                {accountStatus.phase === "replaced" && (
                  <p className="card-subtitle" style={{ marginTop: 0, color: "var(--attention)" }} data-testid="vault-replaced-notice">
                    Another Mac vault replaced this vault as primary. Your local health data is preserved.
                  </p>
                )}
                <p className="card-subtitle" style={{ marginTop: 0 }}>
                  Link this Mac vault once so phones signed in with your Google account can discover it and request
                  one-tap approval.
                </p>
                <button
                  type="button"
                  className="btn sm primary"
                  disabled={busy}
                  data-testid="link-google-account-btn"
                  onClick={() => {
                    setBusy(true);
                    setAccountNotice(null);
                    void onStartAccountLink()
                      .then((res) => {
                        window.open(res.verify_url, "_blank", "noopener,noreferrer");
                      })
                      .catch((e) => setAccountNotice(e instanceof Error ? e.message : "Failed to start link"))
                      .finally(() => setBusy(false));
                  }}
                >
                  Link to Google account
                </button>
              </div>
            ) : accountStatus.phase === "pending_link" && pendingLink ? (
              <div
                style={{
                  marginTop: 10,
                  padding: 12,
                  borderRadius: "var(--radius-control)",
                  background: "var(--bg-elevated)",
                  border: "1px solid var(--border-strong)",
                }}
                data-testid="pending-account-link-box"
              >
                <div className="card-subtitle">Enter or confirm this 8-character code on app.hearthfit.app (10-min TTL)</div>
                <div
                  className="mono"
                  style={{ fontSize: 22, fontWeight: 700, letterSpacing: "0.08em", margin: "6px 0" }}
                  data-testid="account-link-code"
                >
                  {pendingLink.code}
                </div>
                <div style={{ display: "flex", gap: 8, flexWrap: "wrap", marginTop: 8 }}>
                  <a
                    href={pendingLink.verify_url}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="btn sm primary"
                    data-testid="open-control-plane-link"
                  >
                    Open app.hearthfit.app
                  </a>
                  <button
                    type="button"
                    className="btn sm"
                    disabled={busy}
                    data-testid="poll-account-link-btn"
                    onClick={() => {
                      setBusy(true);
                      void onPollAccountLink().finally(() => setBusy(false));
                    }}
                  >
                    Check Now
                  </button>
                  <button
                    type="button"
                    className="btn sm"
                    disabled={busy}
                    data-testid="cancel-account-link-btn"
                    onClick={() => {
                      setBusy(true);
                      void onCancelAccountLink().finally(() => setBusy(false));
                    }}
                  >
                    Cancel
                  </button>
                </div>
              </div>
            ) : accountStatus.phase === "awaiting_local_confirmation" && linkedAccount ? (
              <div
                style={{
                  marginTop: 10,
                  padding: 12,
                  borderRadius: "var(--radius-control)",
                  background: "var(--bg-elevated)",
                  border: "1px solid var(--border-strong)",
                }}
                data-testid="local-confirmation-box"
              >
                <div style={{ fontWeight: 600 }}>Confirm linked Google account on this Mac</div>
                <p className="card-subtitle" style={{ margin: "6px 0" }}>
                  Linked account: <strong data-testid="linked-account-email">{linkedAccount.email}</strong>. Automatic
                  phone requests stay disabled until you confirm this is the account you expect.
                </p>
                <div style={{ display: "flex", gap: 8, marginTop: 8 }}>
                  <button
                    type="button"
                    className="btn sm primary"
                    disabled={busy}
                    data-testid="confirm-local-account-btn"
                    onClick={() => {
                      setBusy(true);
                      void onConfirmAccountLink(linkedAccount.google_sub, linkedAccount.email)
                        .then(() => setAccountNotice("Account confirmed. Automatic phone enrollment requests enabled."))
                        .catch((e) => setAccountNotice(e instanceof Error ? e.message : "Confirmation failed"))
                        .finally(() => setBusy(false));
                    }}
                  >
                    Confirm &amp; Enable Auto Pairing
                  </button>
                  <button
                    type="button"
                    className="btn sm danger"
                    disabled={busy}
                    data-testid="reject-local-account-btn"
                    onClick={() => {
                      setBusy(true);
                      void onUnlinkAccount().finally(() => setBusy(false));
                    }}
                  >
                    Reject &amp; Unlink
                  </button>
                </div>
              </div>
            ) : accountStatus.phase === "active" && linkedAccount ? (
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

        {pendingEnrollments.length > 0 && (
          <div className="card" style={{ padding: 14 }} data-testid="pending-enrollments-card">
            <div style={{ fontWeight: 600, marginBottom: 8 }}>
              Approve New Phone ({pendingEnrollments.length})
            </div>
            <p className="card-subtitle" style={{ marginTop: 0, marginBottom: 10 }}>
              Verify that the matching key code below matches the code shown on your phone before approving.
            </p>
            <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
              {pendingEnrollments.map((req) => (
                <div
                  key={req.request_id}
                  style={{
                    padding: 12,
                    borderRadius: "var(--radius-control)",
                    background: "var(--bg-elevated)",
                    border: "1px solid var(--border-strong)",
                  }}
                  data-testid={`pending-enrollment-${req.request_id}`}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
                    <div>
                      <div style={{ fontWeight: 600 }}>
                        {req.display_name} · <span style={{ textTransform: "uppercase" }}>{req.platform}</span>
                      </div>
                      <div className="card-subtitle">
                        Matching code (compare on phone):{" "}
                        <strong className="mono" data-testid={`matching-code-${req.request_id}`}>
                          {req.matching_code}
                        </strong>
                      </div>
                    </div>
                    <SourceMark source={req.ecosystem === "ios" ? "apple" : "fitbit"} />
                  </div>
                  <div style={{ display: "flex", gap: 8, marginTop: 10, justifyContent: "flex-end" }}>
                    <button
                      type="button"
                      className="btn sm danger"
                      disabled={busy}
                      data-testid={`deny-enrollment-${req.request_id}`}
                      onClick={() => {
                        setBusy(true);
                        void onDenyEnrollment(req.request_id).finally(() => setBusy(false));
                      }}
                    >
                      Deny
                    </button>
                    <button
                      type="button"
                      className="btn sm primary"
                      disabled={busy}
                      data-testid={`approve-enrollment-${req.request_id}`}
                      onClick={() => {
                        setBusy(true);
                        void onApproveEnrollment(req.request_id, req.matching_code).finally(() => setBusy(false));
                      }}
                    >
                      Approve
                    </button>
                  </div>
                </div>
              ))}
            </div>
          </div>
        )}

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

        <div className="card manual-pairing" style={{ padding: 14 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10 }}>
            <div style={{ fontWeight: 600 }}>Pair New Phone (Manual 5-Min Code / QR)</div>
            <button
              type="button"
              className="btn sm primary"
              disabled={busy}
              autoFocus={focusPairing}
              data-testid="init-pairing-btn"
              onClick={() => {
                setBusy(true);
                void onInitPairing()
                  .then((res) => setPairing(res))
                  .finally(() => setBusy(false));
              }}
            >
              Generate Code
            </button>
          </div>
          {pairing ? (
            <div
              style={{
                padding: 12,
                borderRadius: "var(--radius-control)",
                background: "var(--bg-elevated)",
                border: "1px solid var(--border-strong)",
              }}
            >
              <div className="card-subtitle">One-time 5-minute manual pairing code</div>
              <div
                className="mono"
                style={{ fontSize: 22, fontWeight: 700, letterSpacing: "0.08em", margin: "6px 0" }}
                data-testid="pairing-code-value"
              >
                {pairing.code}
              </div>
              <div className="card-subtitle" style={{ marginTop: 8 }}>
                Pinned Vault X25519 Public Key (64 hex — verify on phone):
              </div>
              <div className="mono" style={{ fontSize: 12, wordBreak: "break-all", marginTop: 4 }} data-testid="pairing-pubkey-full">
                {pairing.vault_pubkey_x25519}
              </div>
              <div style={{ marginTop: 8, display: "flex", gap: 8 }}>
                <button
                  type="button"
                  className="btn sm"
                  onClick={() => void navigator.clipboard?.writeText(pairing.vault_pubkey_x25519)}
                >
                  Copy Full Key
                </button>
              </div>
            </div>
          ) : (
            <p className="card-subtitle" style={{ margin: 0 }}>
              Generate a short-lived code to pair over LAN/Tailscale without a Google account.
            </p>
          )}
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          <div style={{ fontWeight: 600 }}>Paired Devices</div>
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
                        {dev.account_linked ? "Account-linked" : "Manual"}
                      </span>
                    )}
                  </div>
                  <div className="card-subtitle" style={{ marginTop: 4, color: "var(--text-secondary)" }}>
                    {dev.revoked
                      ? "Revoked — future sync blocked (HTTP 403); existing health records remain intact."
                      : "E2EE key verified in local Keychain."}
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
                ) : (
                  <button
                    type="button"
                    className="btn sm"
                    onClick={() => void onInitPairing().then((res) => setPairing(res))}
                  >
                    Re-pair Device
                  </button>
                )}
              </div>
            </div>
          ))}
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
