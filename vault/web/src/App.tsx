import { useCallback, useEffect, useState } from "react";
import {
  api,
  bootstrapOwnerTokenFromHash,
  clearOwnerToken,
  setOwnerToken,
  UnauthorizedError,
} from "./api";
import type {
  AccountStatusResponse,
  AiKeyMetadata,
  AuditResponse,
  ComparisonDetail,
  ComparisonSummary,
  DevicesResponse,
  DiagnosticsResponse,
  OverviewResponse,
  PolicyResponse,
  TriageResponse,
  VaultHealth,
} from "./types";
import { ComparisonStudioView } from "./views/ComparisonStudioView";
import { IntervalAuditView } from "./views/IntervalAuditView";
import { OverviewView } from "./views/OverviewView";
import { TriageView } from "./views/TriageView";
import { VaultDevicesDrawer } from "./views/VaultDevicesDrawer";
import { type AppearanceMode, useAppearance } from "./theme";

type Tab = "overview" | "triage" | "compare" | "audit";

export function App({ showDevices = false }: { showDevices?: boolean }) {
  const [tab, setTab] = useState<Tab>("overview");
  const { appearance, setAppearance } = useAppearance();
  const [drawerOpen, setDrawerOpen] = useState(showDevices);
  const [joined, setJoined] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [needsAuth, setNeedsAuth] = useState(false);
  const [tokenInput, setTokenInput] = useState("");

  const [health, setHealth] = useState<VaultHealth | null>(null);
  const [overview, setOverview] = useState<OverviewResponse | null>(null);
  const [triage, setTriage] = useState<TriageResponse | null>(null);
  const [comparisons, setComparisons] = useState<ComparisonSummary[]>([]);
  const [compDetail, setCompDetail] = useState<ComparisonDetail | null>(null);
  const [audit, setAudit] = useState<{ reportingDate: string; data: AuditResponse } | null>(null);
  const [policy, setPolicy] = useState<PolicyResponse | null>(null);
  const [devices, setDevices] = useState<DevicesResponse | null>(null);
  const [diagnostics, setDiagnostics] = useState<DiagnosticsResponse | null>(null);
  const [accountStatus, setAccountStatus] = useState<AccountStatusResponse | null>(null);
  const [aiKeys, setAiKeys] = useState<AiKeyMetadata[]>([]);
  const [unpairedSnapshot, setUnpairedSnapshot] = useState<{
    ios_workout_id: string;
    android_workout_id: string;
    title: string;
  } | null>(null);

  const refreshAll = useCallback(async () => {
    try {
      // Overview and audit share the same 06:00–06:00 UTC reporting day.
      const reportingDate = new Date(Date.now() - 6 * 3600_000).toISOString().slice(0, 10);
      const [h, ov, tr, cmps, aud, pol, devs, diag, acct, keysResp] = await Promise.all([
        api.getHealth(),
        api.getOverview(reportingDate),
        api.getTriage(),
        api.getComparisons(),
        api.getAudit(reportingDate),
        api.getPolicy(),
        api.getDevices(),
        api.getDiagnostics(),
        api.getAccountStatus().catch(() => null),
        api.getAiKeys().catch(() => null),
      ]);
      setHealth(h);
      setOverview(ov);
      setTriage(tr);
      setComparisons(cmps.comparisons);
      setAudit({ reportingDate, data: aud });
      setPolicy(pol);
      setDevices(devs);
      setDiagnostics(diag);
      setAccountStatus(acct && acct.phase ? acct : null);
      setAiKeys(Array.isArray(keysResp?.providers) ? keysResp.providers : []);

      if (cmps.comparisons.length > 0) {
        const det = await api.getComparisonDetail(cmps.comparisons[0].pair_id);
        setCompDetail(det);
      } else {
        setCompDetail(null);
      }
      setNeedsAuth(false);
      setError(null);
    } catch (e) {
      if (e instanceof UnauthorizedError) {
        setNeedsAuth(true);
        setError(null);
      } else {
        setError(e instanceof Error ? e.message : "Failed to load PulseBridge Vault data");
      }
    }
  }, []);

  useEffect(() => {
    bootstrapOwnerTokenFromHash();
    void refreshAll();
  }, [refreshAll]);

  const refreshAccount = useCallback(async () => {
    setAccountStatus(await api.getAccountStatus());
  }, []);

  useEffect(() => {
    if (!devices || needsAuth) return;
    const previous = new Set(devices.devices.filter(d => !d.revoked).map(d => d.id));
    let stopped = false;
    async function refresh() {
      const next = await api.getDevices();
      if (stopped) return;
      const added = next.devices.filter(d => !d.revoked && !previous.has(d.id));
      if (added.length) setJoined(added.map(d => d.display_name).join(", "));
      setDevices(next);
      if (drawerOpen) await refreshAccount();
    }
    const timer = window.setInterval(() => void refresh().catch(() => {}), 5000);
    const open = () => {
      setDrawerOpen(true);
      void refreshAccount().catch(() => {});
    };
    window.addEventListener("hearthfit-devices", open);
    return () => {
      stopped = true;
      window.clearInterval(timer);
      window.removeEventListener("hearthfit-devices", open);
    };
  }, [devices, drawerOpen, needsAuth, refreshAccount]);

  const sprintUnpaired = comparisons.length === 0 && unpairedSnapshot !== null;

  const handleTriageDecision = async (
    iosId: string,
    androidId: string,
    decision: "keep_separate" | "pair" | "undo",
  ) => {
    await api.postTriageDecision(iosId, androidId, decision);
    await refreshAll();
  };

  const handleUnpair = async (pairId: string, iosId: string, androidId: string, title: string) => {
    await api.unpairComparison(pairId);
    setUnpairedSnapshot({ ios_workout_id: iosId, android_workout_id: androidId, title });
    await refreshAll();
  };

  const handleRestorePair = async (iosId: string, androidId: string) => {
    await api.restoreComparisonPair(iosId, androidId);
    setUnpairedSnapshot(null);
    await refreshAll();
  };

  const handleSwitchPolicy = async (primaryWatchId: "apple_watch_ultra_3" | "fitbit_air") => {
    await api.appendPolicy(
      primaryWatchId,
      `Switched primary watch to ${primaryWatchId === "apple_watch_ultra_3" ? "Apple Watch Ultra 3" : "Fitbit Air"} in Web Dashboard`,
    );
    await refreshAll();
  };

  const navItems: Array<{ id: Tab; label: string; badge?: number }> = [
    { id: "overview", label: "Overview" },
    { id: "compare", label: "Comparison Studio", badge: comparisons.length },
    { id: "triage", label: "Dedupe & Triage", badge: triage?.needs_review_count ?? 0 },
    { id: "audit", label: "Interval Audit" },
  ];

  return (
    <div className="app-shell">
      <aside className="sidebar" aria-label="Primary navigation">
        <div className="brand-lockup">
          <div className="brand-mark" aria-hidden="true">
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none">
              <circle cx="8" cy="12" r="4" stroke="var(--apple)" strokeWidth="2.2" />
              <polygon points="16,8 20,12 16,16 12,12" stroke="var(--fitbit)" strokeWidth="2" />
            </svg>
          </div>
          <div>
            <div className="brand-title">PulseBridge</div>
            <div className="brand-sub">Personal Health Vault</div>
          </div>
        </div>

        <nav className="nav-list">
          {navItems.map((item) => (
            <button
              key={item.id}
              type="button"
              className="nav-btn"
              aria-current={tab === item.id ? "page" : undefined}
              data-testid={`nav-${item.id}`}
              onClick={() => setTab(item.id)}
            >
              <span>{item.label}</span>
              {item.badge != null && item.badge > 0 && (
                <span className={`pill ${item.id === "triage" ? "attention" : ""}`}>{item.badge}</span>
              )}
            </button>
          ))}
        </nav>

        <div className="vault-chip">
          <div className="vault-chip-row">
            <span style={{ display: "flex", alignItems: "center", gap: 6, fontWeight: 600 }}>
              <span className={`status-dot ${health?.paused ? "warn" : "ok"}`} />
              {health?.paused ? "Vault Paused" : "Mac mini Vault"}
            </span>
            <span className="mono">{health?.relay.mode ?? "local"}</span>
          </div>
          <div className="vault-chip-row" style={{ color: "var(--text-muted)" }}>
            <span>{devices?.verified_keys_count ?? 0} verified keys</span>
            <button type="button" className="btn sm" onClick={() => setDrawerOpen(true)}>
              Vault
            </button>
          </div>
        </div>
      </aside>

      <div className="main-area">
        <header className="topbar">
          <div className="topbar-left">
            <h1 className="topbar-title">
              {tab === "overview"
                ? "Daily Health Overview"
                : tab === "compare"
                  ? "Comparison Studio"
                  : tab === "triage"
                    ? "Dedupe & Triage Inbox"
                    : "Interval Audit & Minute-by-Minute"}
            </h1>
            {tab === "overview" && overview && !needsAuth && (
              <time className="pill" dateTime={overview.date}>
                {new Date(overview.date + "T00:00:00Z").toLocaleDateString("en-US", {
                  weekday: "short", month: "short", day: "numeric", year: "numeric", timeZone: "UTC",
                })}
              </time>
            )}
          </div>
          <div className="topbar-actions">
            <div
              className="theme-segmented"
              role="group"
              aria-label="Appearance"
              data-testid="appearance-selector"
            >
              {(["system", "light", "dark"] as AppearanceMode[]).map((mode) => (
                <button
                  key={mode}
                  type="button"
                  className="theme-segmented-btn"
                  aria-pressed={appearance === mode}
                  data-testid={`appearance-${mode}`}
                  onClick={() => setAppearance(mode)}
                >
                  {mode === "system" ? "System" : mode === "light" ? "Light" : "Dark"}
                </button>
              ))}
            </div>
            <button
              type="button"
              className="btn sm"
              data-testid="open-vault-drawer-btn"
              onClick={() => setDrawerOpen(true)}
            >
              Vault &amp; Devices
            </button>
          </div>
        </header>

        <nav className="mobile-nav" aria-label="Mobile navigation">
          {navItems.map((item) => (
            <button
              key={item.id}
              type="button"
              className={`btn sm ${tab === item.id ? "primary" : ""}`}
              onClick={() => setTab(item.id)}
            >
              {item.label}
            </button>
          ))}
        </nav>

        <main className="content">
          {joined && <div role="status" className="banner">
            <span>{joined} joined your vault.</span>
            <button className="btn sm" onClick={() => { setDrawerOpen(true); setJoined(""); }}>Review devices</button>
            <button className="btn sm" onClick={() => setJoined("")}>Dismiss</button>
          </div>}
          {error && (
            <div className="banner error" role="alert">
              <span>{error}</span>
              <button type="button" className="btn sm" onClick={() => void refreshAll()}>
                Retry
              </button>
            </div>
          )}

          {needsAuth ? (
            <section className="card" style={{ maxWidth: 460, margin: "40px auto" }} data-testid="owner-auth-gate">
              <h2 className="card-title">Unlock PulseBridge Vault</h2>
              <p className="card-subtitle" style={{ marginTop: 6 }}>
                Enter your Mac mini Vault owner token to access personal health data, pairing controls, and reconciliation tools.
              </p>
              <form
                style={{ display: "flex", gap: 8, marginTop: 16 }}
                onSubmit={(e) => {
                  e.preventDefault();
                  if (!tokenInput.trim()) return;
                  setOwnerToken(tokenInput.trim());
                  setTokenInput("");
                  void refreshAll();
                }}
              >
                <input
                  type="password"
                  value={tokenInput}
                  onChange={(e) => setTokenInput(e.target.value)}
                  placeholder="Vault owner token"
                  data-testid="owner-token-input"
                  style={{
                    flex: 1,
                    padding: "8px 12px",
                    borderRadius: "var(--radius-control)",
                    border: "1px solid var(--border-strong)",
                    background: "var(--bg-input)",
                  }}
                />
                <button type="submit" className="btn primary" data-testid="owner-token-submit">
                  Unlock
                </button>
              </form>
              <button
                type="button"
                className="btn sm"
                style={{ marginTop: 12 }}
                onClick={() => {
                  clearOwnerToken();
                  setTokenInput("");
                }}
              >
                Clear Stored Token
              </button>
            </section>
          ) : !overview ? (
            <div className="card">Loading PulseBridge Vault…</div>
          ) : tab === "overview" ? (
            <OverviewView
              overview={overview}
              devices={devices}
              sprintUnpaired={sprintUnpaired}
              onNavigate={setTab}
              onOpenVaultDrawer={() => setDrawerOpen(true)}
            />
          ) : tab === "compare" ? (
            <ComparisonStudioView
              comparisons={comparisons}
              detail={compDetail}
              unpairedSnapshot={unpairedSnapshot}
              onUnpair={handleUnpair}
              onRestorePair={handleRestorePair}
            />
          ) : tab === "triage" && triage ? (
            <TriageView triage={triage} onDecision={handleTriageDecision} />
          ) : tab === "audit" && audit && policy ? (
            <IntervalAuditView
              key={audit.reportingDate}
              reportingDate={audit.reportingDate}
              audit={audit.data}
              policy={policy}
              sprintUnpaired={sprintUnpaired}
              onSwitchPolicy={handleSwitchPolicy}
            />
          ) : null}
        </main>
      </div>

      <VaultDevicesDrawer
        open={drawerOpen}
        health={health}
        devices={devices}
        diagnostics={diagnostics}
        accountStatus={accountStatus}
        aiKeys={aiKeys}
        refreshAccount={refreshAccount}
        onClose={() => setDrawerOpen(false)}
        onSaveAiKey={async (provider, apiKey) => {
          await api.saveAiKey(provider, apiKey);
          await refreshAll();
        }}
        onDeleteAiKey={async (provider) => {
          await api.deleteAiKey(provider);
          await refreshAll();
        }}
        onTogglePause={async (paused) => {
          await api.setVaultPaused(paused);
          await refreshAll();
        }}
        onRevokeDevice={async (id) => {
          const res = await api.revokeDevice(id);
          await refreshAll();
          return res;
        }}
        onUnlinkAccount={async () => {
          await api.unlinkAccount();
          await refreshAll();
        }}
        onSignOutEverywhere={async () => {
          await api.signOutEverywhere();
          await refreshAll();
        }}
        onDrainRevocations={async () => {
          await api.drainPendingRevocations();
          await refreshAll();
        }}
      />
    </div>
  );
}
