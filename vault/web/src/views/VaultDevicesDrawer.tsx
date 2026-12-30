import { useState } from "react";
import { SourceMark } from "../components/SourceMark";
import type { DevicesResponse, DiagnosticsResponse, VaultHealth } from "../types";

interface VaultDevicesDrawerProps {
  open: boolean;
  health: VaultHealth | null;
  devices: DevicesResponse | null;
  diagnostics: DiagnosticsResponse | null;
  onClose: () => void;
  onTogglePause: (paused: boolean) => Promise<void>;
  onInitPairing: () => Promise<{ code: string; expires_at: string; vault_pubkey_x25519: string }>;
  onRevokeDevice: (id: string) => Promise<void>;
}

export function VaultDevicesDrawer({
  open,
  health,
  devices,
  diagnostics,
  onClose,
  onTogglePause,
  onInitPairing,
  onRevokeDevice,
}: VaultDevicesDrawerProps) {
  const [pairing, setPairing] = useState<{
    code: string;
    expires_at: string;
    vault_pubkey_x25519: string;
  } | null>(null);
  const [busy, setBusy] = useState(false);

  if (!open) return null;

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
              SQLCipher AES-256 · macOS Keychain {health?.keychain_active ? "Active" : "Fallback"} · v{health?.version ?? "0.2.0"}
            </p>
          </div>
          <button type="button" className="btn sm" onClick={onClose}>
            Close
          </button>
        </div>

        <div className="card" style={{ padding: 14 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
            <div>
              <div style={{ fontWeight: 600 }}>
                {health?.paused ? "Sync Paused" : "Sync Active"}
              </div>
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

        <div className="card" style={{ padding: 14 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10 }}>
            <div style={{ fontWeight: 600 }}>Pair New Phone (X25519 QR)</div>
            <button
              type="button"
              className="btn sm primary"
              disabled={busy}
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
            <div style={{ padding: 12, borderRadius: "var(--radius-control)", background: "var(--bg-elevated)", border: "1px solid var(--border-strong)" }}>
              <div className="card-subtitle">One-time 5-minute pairing code</div>
              <div className="mono" style={{ fontSize: 22, fontWeight: 700, letterSpacing: "0.08em", margin: "6px 0" }} data-testid="pairing-code-value">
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
              Generate a short-lived code to establish end-to-end encryption with iPhone or Pixel.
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
                  <div style={{ fontWeight: 600 }}>
                    {dev.display_name} {dev.watch_name ? `· ${dev.watch_name}` : ""}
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
                      void onRevokeDevice(dev.id).finally(() => setBusy(false));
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
