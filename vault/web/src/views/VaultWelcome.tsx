import { useEffect, useState } from "react";
import { api } from "../api";
import { App } from "../App";
import { useAppearance } from "../theme";
import type { AccountStatusResponse } from "../types";
import "../styles/welcome.css";

function openBrowser(link: { verify_url: string }) {
  // Wry opens only the pending URL held by the local account service.
  const ipc = (window as Window & { ipc?: { postMessage(message: string): void } }).ipc;
  if (ipc) ipc.postMessage("open-pending-link");
  else window.open(link.verify_url, "_blank", "noopener,noreferrer");
}

export function VaultWelcome() {
  const { appearance, setAppearance } = useAppearance();
  const [status, setStatus] = useState<AccountStatusResponse>();
  const [offline, setOffline] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const pending = status?.pending_link;
  const account = status?.linked_account;
  const confirm = status?.phase === "awaiting_local_confirmation" && account;

  async function refresh() {
    setStatus(await api.getAccountStatus());
    setError("");
  }

  useEffect(() => {
    void refresh().catch(() => setError("Couldn’t reach the local vault."));
  }, []);

  // The tray can also cancel or confirm a link. Re-read local state even when
  // polling fails (including expired codes), and never overlap timers.
  useEffect(() => {
    if ((!pending && !confirm) || busy) return;
    let stopped = false;
    let timer: number;
    async function poll() {
      try {
        const result = pending ? await api.pollAccountLink().catch(() => null) : null;
        const next = await api.getAccountStatus();
        if (stopped) return;
        setStatus(next);
        if (next.pending_link && !result) setError("Couldn’t check the link. Retrying…");
        else setError(next.phase === "unlinked" ? "The link ended. Try again." : "");
      } catch {
        if (stopped) return;
        setError("Couldn’t check the link. Retrying…");
        timer = window.setTimeout(poll, 3000);
      }
    }
    timer = window.setTimeout(poll, 2000);
    return () => { stopped = true; window.clearTimeout(timer); };
  }, [pending, confirm, busy]);

  async function act(action?: () => Promise<unknown>) {
    setBusy(true);
    setError("");
    try {
      await action?.();
      await refresh();
    } catch {
      setError("Couldn’t complete that step. Check your connection and try again.");
    } finally {
      setBusy(false);
    }
  }

  if (offline || status?.phase === "active") return <App showManualPairing={offline} />;

  return (
    <main className="welcome">
      <section>
        <header><span className="hf-mark" aria-hidden="true">HF</span> Hearth Fit Vault</header>
        <h1>{confirm ? "Confirm on this Mac" : pending ? "Check your browser" : "Your vault starts here"}</h1>
        {confirm ? (
          <>
            <p>Is this your Google account? Phones can request approval only after you confirm.</p>
            <strong className="welcome-detail">{account.email}</strong>
            <div className="welcome-actions">
              <button className="btn primary" disabled={busy}
                onClick={() => void act(() => api.confirmAccountLink(account.google_sub, account.email))}>
                Confirm on this Mac
              </button>
              <button className="btn" disabled={busy} onClick={() => void act(api.unlinkAccount)}>Wrong account</button>
            </div>
          </>
        ) : pending ? (
          <>
            <p>Sign in with Google and check that the codes match. Confirm the link in your browser, then return to this Mac.</p>
            <strong className="welcome-detail mono">{pending.code}</strong>
            <div className="welcome-actions">
              <button className="btn primary" onClick={() => openBrowser(pending)}>Open browser</button>
              <button className="btn" disabled={busy} onClick={() => void act(api.cancelAccountLink)}>Cancel</button>
            </div>
          </>
        ) : (
          <>
            <div className="welcome-rail">
              <div><strong>On this Mac</strong>Your vault keeps your workouts and health data encrypted here.</div>
              <div><strong>On your phone</strong>Pair a phone to sync. You decide which devices can connect.</div>
            </div>
            <div className="welcome-choices">
              <button disabled={!status || busy || status.lan_only}
                onClick={() => void act(async () => openBrowser(await api.startAccountLink()))}>
                <img src="/google-g.png" width="24" height="24" alt="" />
                <span><strong>Continue with Google</strong>{status?.lan_only ? "Unavailable in LAN-only mode." : "Find this vault automatically on your phones."}</span>
              </button>
              <button disabled={busy} onClick={() => setOffline(true)}>
                <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true">
                  <rect x="2" y="4" width="20" height="13" rx="2" /><path d="M12 17v3m-5 0h10" />
                </svg>
                <span><strong>Use offline</strong>Pair phones manually with a one-time code.</span>
              </button>
            </div>
          </>
        )}
        {error && <p role="alert">{error} {!status && <button className="btn" onClick={() => void act()}>Retry</button>}</p>}
        <footer>
          <label>Appearance <select value={appearance} onChange={e => setAppearance(e.target.value as typeof appearance)}>
            <option value="system">System</option><option value="light">Light</option><option value="dark">Dark</option>
          </select></label>
        </footer>
      </section>
    </main>
  );
}
