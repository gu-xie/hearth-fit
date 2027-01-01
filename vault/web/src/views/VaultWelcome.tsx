import { useCallback, useEffect, useState } from "react";
import { api } from "../api";
import { App } from "../App";
import { useAppearance } from "../theme";
import type { AccountStatusResponse } from "../types";
import { GoogleSignIn } from "./GoogleSignIn";
import "../styles/welcome.css";

export function VaultWelcome() {
  const { appearance, setAppearance } = useAppearance();
  const [status, setStatus] = useState<AccountStatusResponse>();
  const [offline, setOffline] = useState(false);
  const [error, setError] = useState(false);
  const refresh = useCallback(async () => {
    setStatus(await api.getAccountStatus());
    setError(false);
  }, []);
  useEffect(() => {
    const load = () => void refresh().catch(() => setError(true));
    load();
    window.addEventListener("focus", load);
    return () => window.removeEventListener("focus", load);
  }, [refresh]);

  if (offline || status?.phase === "active") return <App showDevices={!offline} />;

  return (
    <main className="welcome">
      <section>
        <header><span className="hf-mark" aria-hidden="true">HF</span> Hearth Fit Vault</header>
        <h1>Your vault starts here</h1>
        <div className="welcome-rail">
          <div><strong>On this Mac</strong>Your vault keeps your workouts and health data encrypted here.</div>
          <div><strong>On your phone</strong>Sign in with the same Google account to sync automatically.</div>
        </div>
        {status && <GoogleSignIn status={status} refresh={refresh} offline={() => setOffline(true)} />}
        {error && <p role="alert">Couldn’t reach the local vault. <button className="btn"
          onClick={() => void refresh().catch(() => setError(true))}>Retry</button></p>}
        <footer>
          <label>Appearance <select value={appearance} onChange={e => setAppearance(e.target.value as typeof appearance)}>
            <option value="system">System</option><option value="light">Light</option><option value="dark">Dark</option>
          </select></label>
        </footer>
      </section>
    </main>
  );
}
