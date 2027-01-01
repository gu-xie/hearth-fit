import { useEffect, useState } from "react";
import { api } from "../api";
import type { AccountStatusResponse } from "../types";

interface Props {
  status: AccountStatusResponse;
  refresh: () => Promise<void>;
  offline?: () => void;
}

export function GoogleSignIn({ status, refresh, offline }: Props) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const phase = status.google_sign_in?.phase;
  const pending = phase === "pending" || phase === "registering";

  useEffect(() => {
    if (!pending || busy) return;
    const timer = window.setTimeout(() => {
      void refresh().catch(() => setError("Couldn’t check sign-in. Try again."));
    }, 1000);
    return () => window.clearTimeout(timer);
  }, [status, refresh, pending, busy]);

  async function act(action: () => Promise<unknown>) {
    setBusy(true);
    setError("");
    try {
      await action();
      await refresh();
    } catch {
      setError("Couldn’t finish signing in. Check your connection and try again.");
    } finally {
      setBusy(false);
    }
  }

  function start(replace = false) {
    void act(async () => {
      const { url } = await api.startGoogleSignIn(replace);
      // Wry opens the URL retained by the local service, never a webview-supplied URL.
      const ipc = (window as Window & { ipc?: { postMessage(message: string): void } }).ipc;
      if (ipc) ipc.postMessage("open-google-sign-in");
      else window.open(url, "_blank", "noopener,noreferrer");
    });
  }

  const cancel = <button type="button" className="btn" disabled={busy}
    onClick={() => void act(api.cancelGoogleSignIn)}>Cancel</button>;
  const account = status.linked_account;
  return (
    <>
      {pending ? (
        <>
          <p role="status">{phase === "pending" ? "Finish signing in with Google in your browser." : "Connecting this Mac…"}</p>
          {phase === "pending" && <div className="welcome-actions">
            <button className="btn primary" disabled={busy} onClick={() => start()}>Open browser</button>
            {cancel}
          </div>}
        </>
      ) : phase === "replace" ? (
        <>
          <strong>Your account already has a vault</strong>
          <p>Replacing {status.google_sign_in?.device_name} disconnects it and its phones. Data stays on each Mac.</p>
          <div className="welcome-actions">
            <button className="btn danger" disabled={busy} onClick={() => start(true)}>Replace vault</button>
            {cancel}
          </div>
        </>
      ) : status.phase === "awaiting_local_confirmation" && account ? (
        // Existing installations that claimed a vault before the upgrade can finish that link.
        <>
          <p>Finish connecting this Mac to {account.email}?</p>
          <button className="btn primary" disabled={busy}
            onClick={() => void act(() => api.confirmAccountLink(account.google_sub, account.email))}>Connect</button>
          <button className="btn" disabled={busy} onClick={() => void act(api.unlinkAccount)}>Cancel</button>
        </>
      ) : (
        <>
          {phase === "failed" && <p role="alert">Sign-in didn’t finish. Try again with your allowed Google account.</p>}
          <div className={offline ? "welcome-choices" : "welcome-actions"}>
            <button type="button" className="btn primary" disabled={busy || status.lan_only}
              data-testid="link-google-account-btn" onClick={() => start()}>
              <img src="/google-g.png" width="24" height="24" alt="" />
              <span><strong>Continue with Google</strong>{status.lan_only && "Unavailable in local-only mode."}</span>
            </button>
            {offline && <button disabled={busy} onClick={offline}>
              <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true">
                <rect x="2" y="4" width="20" height="13" rx="2" /><path d="M12 17v3m-5 0h10" />
              </svg>
              <span><strong>Use offline</strong>Keep this vault local to your Mac.</span>
            </button>}
          </div>
        </>
      )}
      {error && <p role="alert">{error} <button className="btn" onClick={() => void act(refresh)}>Retry</button></p>}
    </>
  );
}
